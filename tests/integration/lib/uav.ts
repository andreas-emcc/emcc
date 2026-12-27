// The UAV video specs' shared parts (M9 T2, specs/external/uav-end-to-end.spec.ts; M10 T4,
// specs/external/fmv-bit-errors.spec.ts): the outside receiver (a tap on loopback that reads fmv's STANAG 4609 and passes
// it on), ST 0601's sets, a synthetic imagery set, a camera on a simulator track, and the server calls they share.
import { createSocket, type Socket } from 'node:dgram';
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { deflateSync } from 'node:zlib';
import { chromium, expect, type Browser } from '@playwright/test';
import { createLayer, createSymbol, type LiveClient } from './live.mjs';
import type { OwnServer } from './own-server';

export type State = Record<string, any>;
type Event = { entityType: string; entityId: string; operation: string; state: State | null };

// ---------------------------------------------------------------- ST 0601

/** The ST 0601 UAS Datalink Local Set key. */
const UL = Buffer.from('060e2b34020b01010e01030101000000', 'hex');

export type Set601 = { at: number; checksumOk: boolean; tags: Map<number, Buffer> };

function ber(buf: Buffer, i: number): { length: number; next: number } {
  const b = buf[i];
  if (b < 0x80) return { length: b, next: i + 1 };
  const n = b & 0x7f;
  let length = 0;
  for (let k = 0; k < n; k++) length = length * 256 + buf[i + 1 + k];
  return { length, next: i + 1 + n };
}

/** The ST 0601 sets in a KLV unit: each key, its BER length, its local set, the checksum (tag 1, last) checked. */
function sets601(unit: Buffer): Set601[] {
  const found: Set601[] = [];
  let from = 0;
  for (;;) {
    const start = unit.indexOf(UL, from);
    if (start < 0) return found;
    const { length, next } = ber(unit, start + 16);
    const end = next + length;
    if (end > unit.length) return found;
    const tags = new Map<number, Buffer>();
    let i = next;
    while (i < end) {
      const tag = unit[i];
      const l = ber(unit, i + 1);
      tags.set(tag, unit.subarray(l.next, l.next + l.length));
      i = l.next + l.length;
    }
    // ST 0601's checksum: the 16-bit sum, high byte first, from the key's first byte through tag 1's length byte.
    let bcc = 0;
    for (let k = start; k < end - 2; k++) bcc = (bcc + (unit[k] << (8 * ((k - start + 1) % 2)))) & 0xffff;
    const checksum = tags.get(1);
    found.push({ at: Date.now(), checksumOk: checksum !== undefined && checksum.readUInt16BE(0) === bcc, tags });
    from = end;
  }
}

/** A tag's value in ST 0601's units (only the tags these tests read). */
export function value(set: Set601, tag: number): number | string | null {
  const v = set.tags.get(tag);
  if (v === undefined) return null;
  switch (tag) {
    case 2: return Number(v.readBigUInt64BE(0) / 1000n); // ms
    case 3: case 10: return v.toString('latin1');
    case 5: return (v.readUInt16BE(0) * 360) / 0xffff;
    case 13: case 23: return v.readInt32BE(0) === -0x80000000 ? null : (v.readInt32BE(0) * 90) / 0x7fffffff;
    case 14: case 24: return v.readInt32BE(0) === -0x80000000 ? null : (v.readInt32BE(0) * 180) / 0x7fffffff;
    case 15: case 25: return (v.readUInt16BE(0) * 19900) / 0xffff - 900;
    case 16: return (v.readUInt16BE(0) * 180) / 0xffff;
    case 18: return (v.readUInt32BE(0) * 360) / 0xffffffff;
    case 19: return (v.readInt32BE(0) * 180) / 0x7fffffff;
    default: return null;
  }
}

// ---------------------------------------------------------------- the outside receiver

/** fmv's TsMuxer: PAT, PMT on 0x0100, H.264 on 0x0101, KLV on 0x0102. */
const PID = { pat: 0x0000, pmt: 0x0100, video: 0x0101, klv: 0x0102, nul: 0x1fff };

/** One H.264 access unit as the receiver took it from its PES packet. */
export type AccessUnit = {
  /** The PES packet's PTS (90 kHz), or null without one. */
  pts: number | null;
  /** The random access indicator on its first packet. */
  rai: boolean;
  /** Its NAL unit types (Annex B), in order. */
  nals: number[];
  /** The elementary stream bytes (Annex B), kept only while the tap records. */
  data: Buffer | null;
};

/** A transport packet with an adaptation field only (no payload) that carries a PCR. */
function pcrOnly(packet: Buffer): boolean {
  return packet[0] === 0x47 && ((packet[3] >> 4) & 0x3) === 0x2 && packet[4] >= 7 && (packet[5] & 0x10) !== 0;
}

export type Tap = {
  datagrams: number;
  /** Datagrams of one packet with a PCR and no payload (fmv's PCR keeper, M12 FW-6): counted, never bad. */
  pcrDatagrams: number;
  badDatagrams: string[];
  continuityGaps: number;
  /** PES packets whose header did not parse (no start code 00 00 01, or a header longer than the packet). */
  badPes: number;
  sets: Set601[];
  units: AccessUnit[];
  pats: number;
  pmts: number;
  lastAt: number;
  pids: Set<number>;
  /** Keeps each access unit's bytes from now on (they are dropped otherwise, to keep the tap small). */
  record: (on: boolean) => void;
  close: () => Promise<void>;
};

/** The NAL unit types in Annex B bytes. */
function nalTypes(es: Buffer): number[] {
  const types: number[] = [];
  for (let i = 0; i + 3 < es.length; i++) {
    if (es[i] === 0 && es[i + 1] === 0 && es[i + 2] === 1) {
      types.push(es[i + 3] & 0x1f);
      i += 3;
    }
  }
  return types;
}

/** The PTS in a PES header (its flags at 7, its header data from 9), or null. */
function pesPts(packet: Buffer, at: number): number | null {
  if ((packet[at + 7] & 0x80) === 0) return null;
  const p = packet.subarray(at + 9, at + 14);
  return (p[0] & 0x0e) * 2 ** 29 + p[1] * 2 ** 22 + (p[2] & 0xfe) * 2 ** 14 + p[3] * 2 ** 7 + (p[4] >> 1);
}

/**
 * The outside receiver: listens on `port`, reads every datagram and passes it on unchanged to `forward` (an input link),
 * as a ground station that records and relays. It checks each packet's sync byte and continuity counter, reads the
 * KLV's ST 0601 sets and the video's access units (their PTS, random access indicator and NAL types).
 */
export async function startTap(port: number, forward: number): Promise<Tap> {
  const socket: Socket = createSocket('udp4');
  const counters = new Map<number, number>();
  const pes = new Map<number, { parts: Buffer[]; pts: number | null; rai: boolean }>();
  let recording = false;
  const tap: Tap = {
    datagrams: 0, pcrDatagrams: 0, badDatagrams: [], continuityGaps: 0, badPes: 0, sets: [], units: [], pats: 0, pmts: 0, lastAt: 0, pids: new Set(),
    record: (on) => { recording = on; },
    close: () => new Promise((resolve) => socket.close(() => resolve())),
  };
  const finish = (pid: number) => {
    const unit = pes.get(pid);
    pes.delete(pid);
    if (unit === undefined) return;
    const bytes = Buffer.concat(unit.parts);
    if (pid === PID.klv) tap.sets.push(...sets601(bytes));
    else tap.units.push({ pts: unit.pts, rai: unit.rai, nals: nalTypes(bytes), data: recording ? bytes : null });
  };
  socket.on('message', (datagram) => {
    socket.send(datagram, forward, '127.0.0.1');
    tap.datagrams++;
    tap.lastAt = Date.now();
    // 7 x 188 bytes, or (M12, PCA-fmv's FW-6, the owner's choice of 2026-12-13) one packet of the sender's PCR keeper:
    // an adaptation field only, with a PCR, at least every 100 ms between pictures.
    if (datagram.length === 188 && pcrOnly(datagram)) tap.pcrDatagrams++;
    else if (datagram.length !== 7 * 188) tap.badDatagrams.push(`${datagram.length} bytes`);
    for (let p = 0; p + 188 <= datagram.length; p += 188) {
      const packet = datagram.subarray(p, p + 188);
      if (packet[0] !== 0x47) {
        tap.badDatagrams.push(`no sync byte at ${p}`);
        continue;
      }
      const pid = ((packet[1] & 0x1f) << 8) | packet[2];
      tap.pids.add(pid);
      if (pid === PID.nul) continue;
      const hasPayload = (packet[3] & 0x10) !== 0;
      const counter = packet[3] & 0x0f;
      const before = counters.get(pid);
      if (hasPayload && before !== undefined && counter !== ((before + 1) & 0x0f)) tap.continuityGaps++;
      if (hasPayload) counters.set(pid, counter);
      const start = (packet[1] & 0x40) !== 0;
      if (start && pid === PID.pat) tap.pats++;
      if (start && pid === PID.pmt) tap.pmts++;
      if ((pid !== PID.klv && pid !== PID.video) || !hasPayload) continue;
      let at = 4;
      const adaptation = (packet[3] & 0x20) !== 0;
      const rai = adaptation && packet[4] > 0 && (packet[5] & 0x40) !== 0;
      if (adaptation) at += 1 + packet[4];
      if (start) {
        finish(pid);
        if (at + 9 > 188 || packet[at] !== 0 || packet[at + 1] !== 0 || packet[at + 2] !== 1 || at + 9 + packet[at + 8] > 188) {
          tap.badPes++;
          continue;
        }
        const pts = pesPts(packet, at);
        // The PES header: start code, stream id, length, flags, its header length.
        at += 9 + packet[at + 8];
        pes.set(pid, { parts: [], pts, rai });
      }
      const unit = pes.get(pid);
      if (unit !== undefined && at < 188) unit.parts.push(Buffer.from(packet.subarray(at)));
    }
  });
  await new Promise<void>((resolve) => socket.bind(port, '127.0.0.1', () => resolve()));
  return tap;
}

// ---------------------------------------------------------------- the synthetic imagery

const CRC_TABLE = Array.from({ length: 256 }, (_, n) => {
  let c = n;
  for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
  return c >>> 0;
});

function crc32(buf: Buffer): number {
  let c = 0xffffffff;
  for (const b of buf) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

/** A grey PNG, a checkerboard of 64-pixel squares. */
function checkerPng(size: number): Buffer {
  const rows = Buffer.alloc(size * (size + 1));
  for (let y = 0; y < size; y++) {
    rows[y * (size + 1)] = 0;
    for (let x = 0; x < size; x++) rows[y * (size + 1) + 1 + x] = ((x >> 6) + (y >> 6)) % 2 === 0 ? 70 : 190;
  }
  const chunk = (type: string, data: Buffer) => {
    const body = Buffer.concat([Buffer.from(type, 'latin1'), data]);
    const out = Buffer.alloc(body.length + 8);
    out.writeUInt32BE(data.length, 0);
    body.copy(out, 4);
    out.writeUInt32BE(crc32(body), body.length + 4);
    return out;
  };
  const header = Buffer.alloc(13);
  header.writeUInt32BE(size, 0);
  header.writeUInt32BE(size, 4);
  header[8] = 8; // bit depth
  header[9] = 0; // grey
  return Buffer.concat([Buffer.from('89504e470d0a1a0a', 'hex'), chunk('IHDR', header), chunk('IDAT', deflateSync(rows)), chunk('IEND', Buffer.alloc(0))]);
}

/** An imagery set of the test's own (fmv's A1 imagery.json), made by the test, grey, covering the route and its view. */
export function makeImagery(folder: string): void {
  const set = join(folder, 'ita-checker');
  mkdirSync(set, { recursive: true });
  writeFileSync(join(set, 'checker.png'), checkerPng(1024));
  writeFileSync(join(set, 'imagery.json'), JSON.stringify({
    name: 'ITA checkerboard', source: 'Made by the ITA\'s test', licence: 'CC0-1.0', crs: 'EPSG:4326',
    tiles: [{ file: 'checker.png', min: [17.0, 62.2], max: [17.7, 62.6], width: 1024, height: 1024 }],
  }));
}

// ---------------------------------------------------------------- the server

/** An installed Edge or Chrome (they play H.264); `headless: false` shows its windows (one spec's opt-in, EMC2_HEADED). */
export async function installedBrowser({ headless = true }: { headless?: boolean } = {}): Promise<Browser | null> {
  for (const channel of ['msedge', 'chrome']) {
    try {
      return await chromium.launch({ channel, headless });
    } catch {
      // not installed
    }
  }
  return null;
}

/** A server to call: an own server, or one in the login mode with a session's headers (lib/login's `cookieOf`). */
export type ApiTarget = { readonly baseUrl: string; readonly headers?: Record<string, string> };

export async function json(server: ApiTarget, method: string, path: string, body?: unknown): Promise<any> {
  const response = await fetch(`${server.baseUrl}${path}`, {
    method,
    headers: { ...server.headers, ...(body === undefined ? {} : { 'Content-Type': 'application/json' }) },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  expect(response.status, `${method} ${path}: ${text}`).toBe(200);
  return text === '' ? null : JSON.parse(text);
}

/**
 * fmv's ground (M12 F2): from `terrain`'s server service `terrain.heights`, so the height data goes into terrain's
 * height data folder (fmv's own `terrainFolder` is gone). Sets the folder, other settings kept, and waits until
 * terrain's index is ready.
 */
export async function terrainGround(server: ApiTarget, folder: string): Promise<void> {
  const { values } = await json(server, 'GET', '/api/settings/plugins/terrain');
  await json(server, 'PUT', '/api/settings/plugins/terrain', { ...values, heightDataFolder: folder });
  await expect.poll(async () => (await json(server, 'GET', '/api/plugins/terrain/status')).state, { timeout: 30_000, message: 'terrain\'s index is built' }).toBe('ready');
}

export async function fmvSettings(server: ApiTarget, change: (values: State) => State): Promise<State> {
  const { values } = await json(server, 'GET', '/api/settings/plugins/fmv');
  await json(server, 'PUT', '/api/settings/plugins/fmv', change(values));
  return (await json(server, 'GET', '/api/settings/plugins/fmv')).values;
}

async function applied(client: LiveClient, request: { entityType: string; operation: string }): Promise<void> {
  const outcome = await client.change(request);
  expect(outcome, `${request.entityType} ${request.operation}`).toMatchObject({ outcome: 'applied' });
}

/** Every state of an object, in order, with its observed time. */
export function states(client: LiveClient, id: string): Array<{ t: number; at: [number, number]; direction?: number }> {
  return (client.events as Event[])
    .filter((e) => e.entityId === id && e.state !== null)
    .map((e) => ({ t: Date.parse(e.state!.time?.observed ?? '1970-01-01T00:00:00Z'), at: e.state!.geometry.coordinates, direction: e.state!.symbol?.modifiers?.direction }));
}

/** The newest state of each object of a data type and data source. */
export function latest(client: LiveClient, dataType: string, dataSource: string): Map<string, State> {
  const byId = new Map<string, State>();
  for (const e of client.events as Event[]) {
    if (e.entityType !== 'object') continue;
    if (e.state === null) byId.delete(e.entityId);
    else if (e.state.dataType === dataType && e.state.dataSource === dataSource) byId.set(e.entityId, e.state);
  }
  return byId;
}

export type Flight = {
  route: [number, number][];
  speed: number;
  altitude: number;
  azimuth: number;
  depression: number;
  fov: number;
  mission: string;
};

/**
 * A simulator track in Simulation flying `route` at `altitude`, and a uav-simulation camera on it, fixed, sending to
 * the fmv output link `outLinkId`; both started. `live` sees every workspace.
 */
export async function flyCamera(server: ApiTarget, live: LiveClient, outLinkId: string, flight: Flight): Promise<{ trackId: string; cameraId: string; camera: () => Promise<State> }> {
  const layer = createLayer('ITA UAV', { workspace: 'simulator.simulation' });
  await applied(live, layer);
  const track = createSymbol(layer.entityId, 0, { name: 'Hawk 1' }) as any;
  track.data.geometry.coordinates = flight.route[0];
  track.data.symbol = { standard: 'APP-6D', sidc: '10030100001101000000' };
  await applied(live, track);
  const route = createSymbol(layer.entityId, 0, { name: 'ITA UAV route' }) as any;
  route.data = {
    type: 'core.shape', dataType: 'simulator.route', dataSource: 'manual', layerId: layer.entityId,
    geometry: { type: 'LineString', coordinates: flight.route },
    style: { strokeColor: '#2C784C', strokeWidth: 2, strokeDash: 'dash', pointMarkers: 'circle' },
    properties: { name: 'ITA UAV route' }, label: route.data.label,
    extensions: { simulator: { points: flight.route.map((_, i) => (i < flight.route.length - 1 ? { speedKind: 'instant', speed: flight.speed, altitudeKind: 'instant', altitude: flight.altitude } : {})), groups: [], end: 'stop' } },
  };
  await applied(live, route);
  await json(server, 'POST', '/api/plugins/simulator/put-on-route', { route: route.entityId, kind: 'single', objects: [track.entityId] });

  await expect.poll(async () => (await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).outputs as State[], { message: 'the output link on offer' })
    .toContainEqual(expect.objectContaining({ id: `fmv/out-${outLinkId}` }));
  const created = await json(server, 'POST', '/api/plugins/uav-simulation/cameras', {
    platform: track.entityId, mode: 'fixed', azimuth: flight.azimuth, depression: flight.depression, horizontalFov: flight.fov,
    frameSize: '1280x720', frameRate: 25, mission: flight.mission, output: `fmv/out-${outLinkId}`,
  });
  const cameraId: string = created.id ?? created.camera?.id;
  expect(cameraId, `the new camera: ${JSON.stringify(created)}`).toEqual(expect.any(String));
  await json(server, 'POST', '/api/plugins/simulator/routes/start', {});
  await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/start`, {});
  const camera = async () => ((await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).cameras as State[]).find((c) => c.id === cameraId)!;
  await expect.poll(async () => (await camera()).state, { timeout: 15_000, message: 'the camera runs' }).toBe('running');
  return { trackId: track.entityId, cameraId, camera };
}
