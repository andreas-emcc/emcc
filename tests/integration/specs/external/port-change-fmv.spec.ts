// Quick run: @plugin-fmv @plugin-uav-simulation @streams
// Quick run of this file alone (needs an ffmpeg with h264_mf and the ESA's Sundsvall DTED):
//   $env:EMC2_FMV_FFMPEG = '<an ffmpeg.exe, e.g. a release's tools\ffmpeg\ffmpeg.exe>'
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'   (or EMC2_TERRAIN_DTED = '<a DTED folder>')
//   node tests/integration/run.mjs --skip-build -- specs/external/port-change-fmv.spec.ts
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type TestInfo } from '@playwright/test';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { LiveClient } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';
import { flyCamera, fmvSettings, json, type State, terrainGround } from '../../lib/uav';
import { freePort, pluginState, portState } from '../../lib/udp-ports';

// A port change on fmv's UDP links (MCA, 2026-12-01: a user reports that changing a simulator output's port fails, and
// that emcc seems to keep holding the old receiving port; possibly FMV, over UDP, changed while running). The FMV half of
// specs/flows/port-change-gmti.spec.ts: in one emcc on loopback, a uav-simulation camera on a simulator track sends
// through an fmv output link to port P1, and an fmv input link listens on P1 (its stream in GET /streams, its camera
// and arc written). Then the ports change through Settings' API (PUT /api/settings/plugins/fmv, the links' ids kept as
// the Settings page keeps them):
//   1. while the camera runs: both, several times; only the input link's; only the output link's (4: and then the other);
//   2. before the camera's first start;   3. the camera stopped, the ports changed, started again;
//   5. to P2 and back to P1;              6. the links switched off and on after the change.
// After each change: the old port (no emcc endpoint on it, netstat; a new socket can bind it), the new one (held by the
// input link), data passing (the input link's datagram counter rising, its row in GET /streams live), the plugin's status
// line and tasks, and the server log (the run's log check). No restart of emcc. Each result is one annotation line.
// Skipped, with the reason, without EMC2_FMV_FFMPEG or the DTED. About 8 minutes.

test.describe.configure({ timeout: 600_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const OUT_LINK = 'ITA ports out';
const IN_LINK = 'ITA ports in';
const IN_SOURCE = 'ita-ports-in';
const AVOID = [8087, 8089, 18433, 14610, 14611, 14612, 14613];
const PASS_MS = 30_000;
/** East over the sea off Sundsvall, slowly: the track flies for 10 minutes. */
const FLIGHT = { route: [[17.45, 62.35], [17.75, 62.35]] as [number, number][], speed: 25, altitude: 750, azimuth: 90, depression: 30, fov: 20, mission: 'ITA PORTS' };

type Event = { entityType: string; entityId: string; operation: string; state: State | null };
type Ports = { out: number; in: number; enabled?: boolean; inEnabled?: boolean; outEnabled?: boolean };

/** fmv's two links with these ports, their ids and other settings kept (as the Settings page saves them). */
async function setLinks(server: OwnServer, p: Ports): Promise<State> {
  return fmvSettings(server, (v) => {
    const old = (v.links ?? []) as State[];
    const keep = (name: string) => old.find((l) => l.name === name) ?? {};
    return {
      ...v,
      links: [
        { ...keep(OUT_LINK), name: OUT_LINK, direction: 'out', mode: 'udp', address: '127.0.0.1', port: p.out, enabled: p.outEnabled ?? p.enabled ?? true },
        { ...keep(IN_LINK), name: IN_LINK, direction: 'in', mode: 'udp', port: p.in, enabled: p.inEnabled ?? p.enabled ?? true },
      ],
    };
  });
}

type Rig = { server: OwnServer; live: LiveClient; testInfo: TestInfo; camera: () => Promise<State>; cameraId: string };

/** The datagrams the input link's task has received (its Monitor counter; a restarted task counts from 0). */
async function received(r: Rig): Promise<number> {
  const { tasks } = await pluginState(r.server, 'fmv');
  return tasks.filter((t) => t.name.startsWith('l-')).reduce((n, t) => n + (t.counters.datagrams ?? 0), 0);
}

/** Whether datagrams come in: the input link's count rises by 20 or more between two readings 1 s apart, within `ms`. */
async function comesIn(r: Rig, ms: number): Promise<boolean> {
  const until = Date.now() + ms;
  let last = await received(r);
  while (Date.now() < until) {
    await new Promise((resolve) => setTimeout(resolve, 1_000));
    const now = await received(r);
    if (now - last >= 20) return true;
    last = now;
  }
  return false;
}

async function rig(server: OwnServer, testInfo: TestInfo, first: Ports, before?: Ports): Promise<Rig> {
  const live = await LiveClient.open(server.baseUrl);
  await live.subscribe({ workspaces: ['*'] });
  await terrainGround(server, DTED); // fmv's ground from terrain (M12 F2)
  let values = await setLinks(server, first);
  if (before !== undefined) {
    await new Promise((resolve) => setTimeout(resolve, 2_000)); // the links up on the first ports, nothing sent yet
    values = await setLinks(server, before);
  }
  const outLink = (values.links as State[]).find((l) => l.name === OUT_LINK)!;
  const { cameraId, camera } = await flyCamera(server, live, outLink.id, FLIGHT);
  return { server, live, testInfo, camera, cameraId };
}

type Want = { held: number; released: number[]; passes: boolean };

async function check(r: Rig, step: string, want: Want): Promise<void> {
  const t0 = Date.now();
  const passed = await comesIn(r, want.passes ? PASS_MS : 6_000);
  const took = Date.now() - t0;
  let listed = false;
  if (want.passes && passed) {
    listed = await expect.poll(async () => ((await json(r.server, 'GET', '/api/plugins/fmv/streams')) as State[]).some((s) => s.name === IN_LINK && s.state === 'live'), { timeout: PASS_MS }).toBe(true).then(() => true, () => false);
  }
  const held = await portState(r.server, want.held);
  const released = await Promise.all(want.released.map((p) => portState(r.server, p)));
  const plugin = await pluginState(r.server, 'fmv');
  const row = ((await json(r.server, 'GET', '/api/plugins/fmv/streams')) as State[]).find((s) => s.name === IN_LINK);
  const cam = await r.camera();
  const tasks = plugin.tasks.map((t) => `${t.name} ${t.state}${t.reason ? ` (${t.reason})` : ''}`).join(', ');
  const line = [
    `data ${passed ? `comes in (${(took / 1000).toFixed(1)} s)` : 'does not come in'}${want.passes ? `, ${listed ? 'listed live' : 'not listed live'}` : ' (none expected)'}`,
    `${want.held} held by emcc: ${held.emcc.join(' ') || 'no'}`,
    ...released.map((p) => `${p.port} released: ${p.emcc.length === 0 ? 'yes' : `no (${p.emcc.join(' ')})`}, bindable ${p.bindable ? 'yes' : `no (${p.bindError})`}`),
    `GET /streams: ${row === undefined ? 'no row' : `${row.state} ${row.format}${row.message ? ` (${row.message})` : ''}`}`,
    `camera ${cam.state}, output ${cam.outputState}${cam.outputDetail ? ` (${cam.outputDetail})` : ''}`,
    `status ${plugin.state}: ${plugin.detail}`,
    `tasks: ${tasks}`,
  ].join('; ');
  r.testInfo.annotations.push({ type: step, description: line });
  console.log(`${step}: ${line}`);
  expect.soft(passed, `${step}: data ${want.passes ? 'passes' : 'does not pass'}`).toBe(want.passes);
  expect.soft(held.emcc, `${step}: emcc's input link holds ${want.held}`).toContain(`127.0.0.1:${want.held}`);
  for (const p of released) {
    expect.soft(p.emcc, `${step}: emcc no longer holds ${p.port}`).toEqual([]);
    expect.soft(p.bindable, `${step}: ${p.port} can be bound again (${p.bindError})`).toBe(true);
  }
  if (want.passes) expect.soft(listed, `${step}: the input link's row in GET /streams, live`).toBe(true);
}

async function twoPorts(): Promise<[number, number]> {
  const p1 = await freePort(AVOID);
  let p2 = await freePort(AVOID);
  while (p2 === p1) p2 = await freePort(AVOID);
  return [p1, p2];
}

let skipReason: string | null = null;

test.beforeAll(() => {
  if (FFMPEG === undefined || !existsSync(FFMPEG)) skipReason = `set EMC2_FMV_FFMPEG to an ffmpeg with h264_mf; now ${FFMPEG ?? 'unset'}`;
  else if (DTED === '' || !existsSync(join(DTED, 'e017', 'n62.dt2'))) skipReason = `${externalMissing('the Sundsvall DTED', DTED)} (the ESA's external/terrain; or set EMC2_TERRAIN_DTED)`;
});

const SERVER = () => ({ serverArgs: [`--emc2.conversions.ffmpeg=${FFMPEG}`] });

test('scenario 1, the user\'s case: both ports changed while the camera runs, five times over; then only the input link\'s and then the output link\'s, and only the output link\'s and then the input link\'s (scenario 4), twice each way', async ({ browser }, testInfo) => {
  test.skip(skipReason !== null, skipReason ?? '');
  await withM0(testInfo, browser, async ({ server }) => {
    let port = await freePort(AVOID);
    const r = await rig(server, testInfo, { out: port, in: port });
    try {
      await check(r, '1 start on P1', { held: port, released: [], passes: true });
      for (let round = 1; round <= 5; round++) {
        const next = await freePort([...AVOID, port]);
        await setLinks(server, { out: next, in: next });
        await check(r, `1 round ${round}: both ${port} -> ${next}`, { held: next, released: [port], passes: true });
        port = next;
      }
      for (let round = 1; round <= 2; round++) {
        const next = await freePort([...AVOID, port]);
        await setLinks(server, { out: port, in: next });
        await check(r, `4 in first, round ${round}: in ${port} -> ${next}`, { held: next, released: [port], passes: false });
        await setLinks(server, { out: next, in: next });
        await check(r, `4 in first, round ${round}: then out -> ${next}`, { held: next, released: [port], passes: true });
        port = next;
      }
      for (let round = 1; round <= 2; round++) {
        const next = await freePort([...AVOID, port]);
        await setLinks(server, { out: next, in: port });
        await check(r, `4 out first, round ${round}: out ${port} -> ${next}`, { held: port, released: [next], passes: false });
        await setLinks(server, { out: next, in: next });
        await check(r, `4 out first, round ${round}: then in -> ${next}`, { held: next, released: [port], passes: true });
        port = next;
      }
    } finally {
      await r.live.close();
    }
  }, SERVER());
});

test('scenario 2: the ports changed before the camera\'s first start; scenario 3: the camera stopped, the ports changed, started again; scenario 5: to P2 and back to P1, twice', async ({ browser }, testInfo) => {
  test.skip(skipReason !== null, skipReason ?? '');
  await withM0(testInfo, browser, async ({ server }) => {
    const [p1, p2] = await twoPorts();
    const r = await rig(server, testInfo, { out: p1, in: p1 }, { out: p2, in: p2 });
    try {
      await check(r, '2 changed before the first start', { held: p2, released: [p1], passes: true });
      const p3 = await freePort([...AVOID, p1, p2]);
      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${r.cameraId}/stop`, {});
      await setLinks(server, { out: p3, in: p3 });
      await new Promise((resolve) => setTimeout(resolve, 2_000));
      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${r.cameraId}/start`, {});
      await check(r, '3 stopped, changed, started', { held: p3, released: [p1, p2], passes: true });
      for (let round = 1; round <= 2; round++) {
        await setLinks(server, { out: p1, in: p1 });
        await check(r, `5 round ${round}: to P1`, { held: p1, released: [p3], passes: true });
        await setLinks(server, { out: p3, in: p3 });
        await check(r, `5 round ${round}: back to P3`, { held: p3, released: [p1], passes: true });
      }
    } finally {
      await r.live.close();
    }
  }, SERVER());
});

test('scenario 6: after a change, the links switched off (both ports released) and on again; the input link alone off and on; the change made while the links are off', async ({ browser }, testInfo) => {
  test.skip(skipReason !== null, skipReason ?? '');
  await withM0(testInfo, browser, async ({ server }) => {
    const [p1, p2] = await twoPorts();
    const r = await rig(server, testInfo, { out: p1, in: p1 });
    try {
      await check(r, '6 start on P1', { held: p1, released: [], passes: true });
      await setLinks(server, { out: p2, in: p2 });
      await check(r, '6 changed to P2', { held: p2, released: [p1], passes: true });
      await setLinks(server, { out: p2, in: p2, enabled: false });
      await new Promise((resolve) => setTimeout(resolve, 2_000));
      const off = await Promise.all([p1, p2].map((p) => portState(server, p)));
      testInfo.annotations.push({ type: '6 both off', description: off.map((p) => `${p.port}: emcc ${p.emcc.join(' ') || 'none'}, bindable ${p.bindable}`).join('; ') });
      console.log(`6 both off: ${off.map((p) => `${p.port}: emcc ${p.emcc.join(' ') || 'none'}, bindable ${p.bindable}`).join('; ')}`);
      for (const p of off) expect.soft(p.emcc, `6 both off: ${p.port} released`).toEqual([]);
      await setLinks(server, { out: p2, in: p2 });
      await check(r, '6 both on again', { held: p2, released: [p1], passes: true });
      await setLinks(server, { out: p2, in: p2, inEnabled: false });
      await new Promise((resolve) => setTimeout(resolve, 2_000));
      await setLinks(server, { out: p2, in: p2 });
      await check(r, '6 the input link off and on', { held: p2, released: [p1], passes: true });
      await setLinks(server, { out: p2, in: p2, enabled: false });
      await setLinks(server, { out: p1, in: p1, enabled: false });
      await setLinks(server, { out: p1, in: p1 });
      await check(r, '6 changed to P1 while off, then on', { held: p1, released: [p2], passes: true });
    } finally {
      await r.live.close();
    }
  }, SERVER());
});
