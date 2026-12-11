// The ITA's own MAVLink 2 controller (M11 T1; ADR-0069, PCA-mavlink's K1 to K4), written from MAVLink's
// published frame format and common.xml, not from the plugin's code: frames with their CRC (X.25 with
// each message's CRC_EXTRA), MAVLink 2's message signing (the first 6 bytes of SHA-256 over the key and
// the frame up to the timestamp), the few messages the specs need, and the mission protocol's upload and
// download (K5). A UDP socket on 127.0.0.1 that
// a `mavlink` link sends to; it sends to the link's own port. Plain Node.js.
import { createHash, randomBytes } from 'node:crypto';
import { createSocket } from 'node:dgram';

/** The messages the specs use: id, CRC_EXTRA and payload length (MAVLink's common.xml). */
export const MSG = {
  HEARTBEAT: { id: 0, extra: 50, length: 9 },
  GLOBAL_POSITION_INT: { id: 33, extra: 104, length: 28 },
  COMMAND_LONG: { id: 76, extra: 152, length: 33 },
  COMMAND_ACK: { id: 77, extra: 143, length: 10 },
  MISSION_CURRENT: { id: 42, extra: 28, length: 18 },
  MISSION_REQUEST_LIST: { id: 43, extra: 132, length: 3 },
  MISSION_COUNT: { id: 44, extra: 221, length: 9 },
  MISSION_CLEAR_ALL: { id: 45, extra: 232, length: 3 },
  MISSION_ITEM_REACHED: { id: 46, extra: 11, length: 2 },
  MISSION_ACK: { id: 47, extra: 153, length: 8 },
  MISSION_REQUEST_INT: { id: 51, extra: 196, length: 5 },
  MISSION_ITEM_INT: { id: 73, extra: 38, length: 38 },
};
const BY_ID = new Map(Object.values(MSG).map((m) => [m.id, m]));

/** MAV_CMD and MAV_RESULT values (common.xml). */
export const CMD = {
  NAV_WAYPOINT: 16, NAV_LAND: 21, NAV_TAKEOFF: 22, NAV_LOITER_TO_ALT: 31, DO_SET_MODE: 176, DO_MOUNT_CONTROL: 205,
  MISSION_START: 300, COMPONENT_ARM_DISARM: 400, REQUEST_MESSAGE: 512, SET_CAMERA_MODE: 530, SET_CAMERA_ZOOM: 531,
};
export const RESULT = { ACCEPTED: 0, TEMPORARILY_REJECTED: 1, DENIED: 2, UNSUPPORTED: 3, FAILED: 4 };
/** MAV_MISSION_RESULT, MAV_FRAME and MISSION_STATE values (common.xml). */
export const MISSION_RESULT = { ACCEPTED: 0, UNSUPPORTED_FRAME: 2, UNSUPPORTED: 3, NO_SPACE: 4, OPERATION_CANCELLED: 15 };
export const FRAME = { GLOBAL: 0, MISSION: 2, GLOBAL_RELATIVE_ALT_INT: 6 };
export const MISSION_STATE = { NO_MISSION: 1, NOT_STARTED: 2, ACTIVE: 3, PAUSED: 4, COMPLETE: 5 };
/** PX4's custom modes (main, sub) for DO_SET_MODE: AUTO (4) and its sub-mode MISSION (4). */
export const PX4 = { AUTO: 4, AUTO_MISSION: 4 };

/** MAVLink's signing epoch, 2015-01-01 00:00:00 UTC, in ms. */
const EPOCH_MS = Date.UTC(2015, 0, 1);

/** A MAVLink 2 timestamp (10 µs units since 2015) for a time in ms. */
export function timestampOf(ms = Date.now()) {
  return BigInt(ms - EPOCH_MS) * 100n;
}

/** CRC-16/MCRF4XX (MAVLink's X.25 accumulate). */
export function crc16(bytes, crc = 0xffff) {
  for (const b of bytes) {
    let tmp = (b ^ (crc & 0xff)) & 0xff;
    tmp = (tmp ^ (tmp << 4)) & 0xff;
    crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xffff;
  }
  return crc;
}

/** A fresh 32-byte signing key as the credentials file holds it: 64 hex digits. */
export function newKeyHex() {
  return randomBytes(32).toString('hex');
}

/**
 * A MAVLink 2 frame. `sign`: { key (Buffer, 32 bytes), linkId, timestamp (BigInt) }; `corrupt` flips a
 * signature byte (a wrong signature). The payload is sent whole (not truncated), as MAVLink 2 allows.
 */
export function encodeFrame(msg, payload, { sysid = 255, compid = 190, seq = 0, sign = null, corrupt = false } = {}) {
  const header = Buffer.from([0xfd, payload.length, sign ? 0x01 : 0x00, 0, seq & 0xff, sysid, compid, msg.id & 0xff, (msg.id >> 8) & 0xff, (msg.id >> 16) & 0xff]);
  let crc = crc16(header.subarray(1));
  crc = crc16(payload, crc);
  crc = crc16([msg.extra], crc);
  const crcBytes = Buffer.from([crc & 0xff, crc >> 8]);
  const frame = Buffer.concat([header, payload, crcBytes]);
  if (!sign) return frame;
  const ts = Buffer.alloc(6);
  ts.writeUIntLE(Number(sign.timestamp), 0, 6);
  const signedPart = Buffer.concat([frame, Buffer.from([sign.linkId]), ts]);
  const signature = createHash('sha256').update(sign.key).update(signedPart).digest().subarray(0, 6);
  if (corrupt) signature[0] ^= 0xff;
  return Buffer.concat([signedPart, signature]);
}

/** Parses one datagram's MAVLink 2 frames: { msgid, sysid, compid, seq, signed, linkId, timestamp, payload, raw }. */
export function decodeFrames(data) {
  const frames = [];
  let at = 0;
  while (at + 12 <= data.length) {
    if (data[at] !== 0xfd) {
      at++;
      continue;
    }
    const length = data[at + 1];
    const signed = (data[at + 2] & 0x01) !== 0;
    const total = 10 + length + 2 + (signed ? 13 : 0);
    if (at + total > data.length) break;
    const msgid = data[at + 7] | (data[at + 8] << 8) | (data[at + 9] << 16);
    const payload = Buffer.alloc(Math.max(length, BY_ID.get(msgid)?.length ?? 0));
    data.copy(payload, 0, at + 10, at + 10 + length);
    const s = at + 10 + length + 2;
    frames.push({
      msgid,
      sysid: data[at + 5],
      compid: data[at + 6],
      seq: data[at + 4],
      signed,
      linkId: signed ? data[s] : null,
      timestamp: signed ? data.readUIntLE(s + 1, 6) : null,
      payload,
      raw: Buffer.from(data.subarray(at, at + total)),
    });
    at += total;
  }
  return frames;
}

/** Whether a signed frame's signature is right for `key` (the first 6 bytes of SHA-256 over the key and the frame up to the timestamp). */
export function signatureValid(frame, key) {
  if (!frame.signed) return false;
  const raw = frame.raw;
  const expected = createHash('sha256').update(key).update(raw.subarray(0, raw.length - 6)).digest().subarray(0, 6);
  return expected.equals(raw.subarray(raw.length - 6));
}

/** HEARTBEAT of a ground control station (MAV_TYPE_GCS 6, MAV_AUTOPILOT_INVALID 8). */
export function heartbeat() {
  const p = Buffer.alloc(9);
  p.writeUInt32LE(0, 0);
  p[4] = 6;
  p[5] = 8;
  p[8] = 3;
  return p;
}

/** COMMAND_LONG to a vehicle's autopilot (component 1). */
export function commandLong(command, target, params = [], { targetComponent = 1 } = {}) {
  const p = Buffer.alloc(33);
  for (let i = 0; i < 7; i++) p.writeFloatLE(params[i] ?? 0, i * 4);
  p.writeUInt16LE(command, 28);
  p[30] = target;
  p[31] = targetComponent;
  p[32] = 0;
  return p;
}

/** COMMAND_ACK's fields. */
export function commandAck(frame) {
  return { command: frame.payload.readUInt16LE(0), result: frame.payload[2], targetSystem: frame.payload[8], targetComponent: frame.payload[9] };
}

/** MISSION_COUNT (mission_type 0) to a vehicle's autopilot. */
export function missionCount(target, count) {
  const p = Buffer.alloc(9);
  p.writeUInt16LE(count, 0);
  p[2] = target;
  p[3] = 1;
  return p;
}

/** MISSION_REQUEST_LIST or MISSION_CLEAR_ALL (mission_type 0) to a vehicle's autopilot. */
export function missionTarget(target) {
  return Buffer.from([target, 1, 0]);
}

/** MISSION_REQUEST_INT for item `seq` (a download). */
export function missionRequest(target, seq) {
  const p = Buffer.alloc(5);
  p.writeUInt16LE(seq, 0);
  p[2] = target;
  p[3] = 1;
  return p;
}

/**
 * One mission item for MISSION_ITEM_INT: { command, frame, params: [p1..p4], lat, lon (degrees, or 0),
 * z }. `seq` is given when it is sent.
 */
export function missionItem(target, seq, { command, frame = FRAME.MISSION, params = [], lat = 0, lon = 0, z = 0 }) {
  const p = Buffer.alloc(38);
  for (let i = 0; i < 4; i++) p.writeFloatLE(params[i] ?? 0, i * 4);
  p.writeInt32LE(Math.round(lat * 1e7), 16);
  p.writeInt32LE(Math.round(lon * 1e7), 20);
  p.writeFloatLE(z, 24);
  p.writeUInt16LE(seq, 28);
  p.writeUInt16LE(command, 30);
  p[32] = target;
  p[33] = 1;
  p[34] = frame;
  p[35] = seq === 0 ? 1 : 0;
  p[36] = 1;
  return p;
}

/** MISSION_ITEM_INT's fields, from a frame the vehicle sent. */
export function missionItemOf(frame) {
  const p = frame.payload;
  return {
    seq: p.readUInt16LE(28), command: p.readUInt16LE(30), frame: p[34],
    params: [0, 1, 2, 3].map((i) => p.readFloatLE(i * 4)), lat: p.readInt32LE(16) / 1e7, lon: p.readInt32LE(20) / 1e7, z: p.readFloatLE(24),
  };
}

/** MISSION_CURRENT's fields. */
export function missionCurrentOf(frame) {
  const p = frame.payload;
  return { seq: p.readUInt16LE(0), total: p.readUInt16LE(2), state: p[4], mode: p[5], missionId: p.readUInt32LE(6) };
}

/**
 * A controller on a UDP socket of its own on 127.0.0.1 (`port`, the link's `host`/`port`), sending to the
 * link's own port. `received` holds every frame heard, with `at` (ms). `key` (Buffer) signs what it sends
 * unless a send says `sign: false`.
 */
export async function startController({ linkPort, key = null, linkId = 7, sysid = 255, compid = 190 }) {
  const socket = createSocket('udp4');
  const received = [];
  let seq = 0;
  let lastTimestamp = 0n;
  socket.on('message', (data) => {
    const at = Date.now();
    for (const f of decodeFrames(data)) received.push({ ...f, at });
  });
  await new Promise((resolve) => socket.bind(0, '127.0.0.1', resolve));
  const nextTimestamp = () => {
    let t = timestampOf();
    if (t <= lastTimestamp) t = lastTimestamp + 1n;
    lastTimestamp = t;
    return t;
  };
  const frameOf = (msg, payload, { sign = key !== null, corrupt = false, timestamp } = {}) =>
    encodeFrame(msg, payload, { sysid, compid, seq: seq++, sign: sign ? { key, linkId, timestamp: timestamp ?? nextTimestamp() } : null, corrupt });
  const sendRaw = (frame) => new Promise((resolve, reject) => socket.send(frame, linkPort, '127.0.0.1', (e) => (e ? reject(e) : resolve(frame))));
  return {
    port: socket.address().port,
    received,
    frameOf,
    sendRaw,
    send: (msg, payload, options) => sendRaw(frameOf(msg, payload, options)),
    /** Frames heard from `sysid` (a vehicle) of message `msg`, after `since` (ms). */
    heard: (vehicle, msg, since = 0) => received.filter((f) => f.sysid === vehicle && (msg === undefined || f.msgid === msg.id) && f.at >= since),
    /** The COMMAND_ACKs for `command` from `vehicle` after `since`. */
    acks: (vehicle, command, since = 0) =>
      received.filter((f) => f.sysid === vehicle && f.msgid === MSG.COMMAND_ACK.id && f.at >= since).map(commandAck).filter((a) => a.command === command),
    /**
     * Uploads a mission to `vehicle` as a ground control station does: MISSION_COUNT, then each item the
     * vehicle asks for with MISSION_REQUEST_INT, until its MISSION_ACK. `ignoreOnce` names a sequence
     * number whose first request goes unanswered (the vehicle must ask again). Gives the ACK's type,
     * the requests in the order heard, and how long the item asked again waited.
     */
    async uploadMission(vehicle, items, { ignoreOnce = null, timeout = 30_000 } = {}) {
      const since = Date.now();
      const requests = [];
      const answered = new Set();
      let ignoredAt = null;
      let askedAgainAfter = null;
      let handled = 0;
      await this.send(MSG.MISSION_COUNT, missionCount(vehicle, items.length));
      while (Date.now() - since < timeout) {
        const from = received.filter((f) => f.sysid === vehicle && f.at >= since);
        const ack = from.find((f) => f.msgid === MSG.MISSION_ACK.id);
        const asked = from.filter((f) => f.msgid === MSG.MISSION_REQUEST_INT.id);
        for (const r of asked.slice(handled)) {
          const seq = r.payload.readUInt16LE(0);
          requests.push(seq);
          if (seq === ignoreOnce && ignoredAt === null) {
            ignoredAt = r.at;
            continue;
          }
          if (seq === ignoreOnce && askedAgainAfter === null) askedAgainAfter = r.at - ignoredAt;
          answered.add(seq);
          if (seq < items.length) await this.send(MSG.MISSION_ITEM_INT, missionItem(vehicle, seq, items[seq]));
        }
        handled = asked.length;
        if (ack !== undefined) return { type: ack.payload[2], requests, askedAgainAfter };
        await new Promise((resolve) => setTimeout(resolve, 20));
      }
      throw new Error(`no MISSION_ACK from ${vehicle} within ${timeout} ms (requests ${requests.join(',')})`);
    },
    /** Downloads `vehicle`'s mission: MISSION_REQUEST_LIST, then each item. Gives the items (missionItemOf). */
    async downloadMission(vehicle, { timeout = 20_000 } = {}) {
      const since = Date.now();
      await this.send(MSG.MISSION_REQUEST_LIST, missionTarget(vehicle));
      const waitFor = async (msg, test) => {
        while (Date.now() - since < timeout) {
          const f = received.find((r) => r.sysid === vehicle && r.msgid === msg.id && r.at >= since && test(r));
          if (f !== undefined) return f;
          await new Promise((resolve) => setTimeout(resolve, 20));
        }
        throw new Error(`no message ${msg.id} from ${vehicle} within ${timeout} ms`);
      };
      const count = (await waitFor(MSG.MISSION_COUNT, () => true)).payload.readUInt16LE(0);
      const items = [];
      for (let seq = 0; seq < count; seq++) {
        await this.send(MSG.MISSION_REQUEST_INT, missionRequest(vehicle, seq));
        items.push(missionItemOf(await waitFor(MSG.MISSION_ITEM_INT, (r) => r.payload.readUInt16LE(28) === seq)));
      }
      await this.send(MSG.MISSION_ACK, Buffer.from([vehicle, 1, MISSION_RESULT.ACCEPTED, 0, 0, 0, 0, 0]));
      return items;
    },
    close: () => new Promise((resolve) => socket.close(() => resolve())),
  };
}
