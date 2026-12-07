// A strict STANAG 4607 decoder, written from the standard's own tables and independent of the plugin's Java
// codec, so that a mistake the encoder and its decoder share still shows. It decodes every segment of every
// packet and lists everything that departs from the format, each with the clause it breaks.
//
// Editions: P1 "4x" is AEDP-4607 Edition A (STANAG 4607 Edition 4), cited as "A 3.4.1"; anything lower is read
// by STANAG 4607 Edition 3's Annex A, cited as "3: 2.4.1". The two lay out every field alike; the enumerations
// and a few rules differ, and the checks follow the packet's own edition.
//
// It holds no data: nothing here comes from a recording.

const pad = (n, w) => String(n).padStart(w, '0');

/** Reads big-endian fields from a buffer between two offsets; a read past the end throws. */
class Reader {
  constructor(buf, at, end) {
    this.buf = buf;
    this.at = at;
    this.end = end;
  }
  need(n) {
    if (this.at + n > this.end) throw new RangeError(`needs ${n} bytes at ${this.at}, ${this.end - this.at} left`);
  }
  left() { return this.end - this.at; }
  u8() { this.need(1); return this.buf[this.at++]; }
  s8() { this.need(1); return this.buf.readInt8(this.at++); }
  u16() { this.need(2); const v = this.buf.readUInt16BE(this.at); this.at += 2; return v; }
  s16() { this.need(2); const v = this.buf.readInt16BE(this.at); this.at += 2; return v; }
  u32() { this.need(4); const v = this.buf.readUInt32BE(this.at); this.at += 4; return v; }
  s32() { this.need(4); const v = this.buf.readInt32BE(this.at); this.at += 4; return v; }
  bytes(n) { this.need(n); const b = this.buf.subarray(this.at, this.at + n); this.at += n; return b; }
  ba32() { return VALUE.ba32(this.u32()); }
  sa32() { return VALUE.sa32(this.u32()); }
  ba16() { return VALUE.ba16(this.u16()); }
  sa16() { return VALUE.sa16(this.u16()); }
  b16() { return VALUE.b16(this.u16()); }
}

/** The format's own number types, from the unsigned integer in the bytes (A Annex C-4). */
export const VALUE = {
  /** BA32: unsigned, 360 / 2^32 degrees a step (A C-4.6). */
  ba32: (v) => v * 360 / 4294967296,
  /** SA32: two's complement, 180 / 2^32 degrees a step (A C-4.7). */
  sa32: (v) => (v | 0) * 180 / 4294967296,
  ba16: (v) => v * 360 / 65536,
  sa16: (v) => ((v << 16) >> 16) * 180 / 65536,
  /** B16: a sign bit, 8 integer bits and 7 fraction bits (A C-4.5). */
  b16: (v) => {
    const magnitude = ((v >> 7) & 0xff) + (v & 0x7f) / 128;
    return v & 0x8000 ? -magnitude : magnitude;
  },
};

// ---------------------------------------------------------------- the enumerations, by edition

const range = (from, to) => Array.from({ length: to - from + 1 }, (_, i) => from + i);
const RADAR_MODES_3 = [...range(0, 5), ...range(11, 21), ...range(31, 38), ...range(51, 55), ...range(61, 65), ...range(81, 88),
  ...range(94, 97), ...range(100, 104), ...range(111, 113), ...range(120, 123)];
const ENUMS = {
  // A Table 3-5 / 3: Table 2-1.4
  exercise: { 3: [0, 1, 2, 128, 129, 130], A: [0, 1, 2, 128, 129, 130] },
  // A Table 3-8 / 3: Table 2-3.1
  platformType: { 3: [...range(0, 39), 255], A: [...range(0, 56), 255] },
  // A Table 3-15 / 3: Table 2-7.1
  sensorType: { 3: [...range(0, 27), 255], A: [...range(0, 35), 255] },
  // A Table 3-16 / 3: Table 2-7.2
  radarMode: { 3: RADAR_MODES_3, A: [...RADAR_MODES_3, ...range(22, 25), 98, ...range(124, 144)] },
  // A Table 3-17, 3-18 / 3: Tables 2-7.3, 2-7.4
  terrainModel: { 3: range(0, 13), A: range(0, 13) },
  geoidModel: { 3: range(0, 3), A: range(0, 3) },
  // A Table 3-11 / 3: Table 2-4.2 (Edition 3 prints the tagging device as 143)
  targetClass: { 3: [...range(0, 13), 126, 127, ...range(128, 141), 143, 254, 255], A: [...range(0, 18), ...range(126, 142), ...range(144, 148), 254, 255] },
  // A Table 4-2 / 3: Table 3-2.1
  requestStatus: { 3: range(0, 10), A: range(0, 10) },
};

export const SEGMENT_NAMES = {
  1: 'mission', 2: 'dwell', 3: 'hrr', 5: 'jobDefinition', 6: 'freeText', 10: 'testAndStatus', 12: 'processingHistory',
  13: 'platformLocation', 101: 'jobRequest', 102: 'jobAcknowledge',
};

/** The dwell's fields in the order of the existence mask's bits (A Figure 3-1), with how each is read. */
const DWELL_FIELDS = [
  ['D2', 'u16'], ['D3', 'u16'], ['D4', 'u8'], ['D5', 'u16'], ['D6', 'u32'], ['D7', 'sa32'], ['D8', 'ba32'], ['D9', 's32'],
  ['D10', 'sa32'], ['D11', 'ba32'], ['D12', 'u32'], ['D13', 'u32'], ['D14', 'u16'], ['D15', 'ba16'], ['D16', 'u32'], ['D17', 's8'],
  ['D18', 'u8'], ['D19', 'u16'], ['D20', 'u16'], ['D21', 'ba16'], ['D22', 'sa16'], ['D23', 'sa16'], ['D24', 'sa32'], ['D25', 'ba32'],
  ['D26', 'b16'], ['D27', 'ba16'], ['D28', 'ba16'], ['D29', 'sa16'], ['D30', 'sa16'], ['D31', 'u8'],
];
const REPORT_FIELDS = [
  ['D32.1', 'u16'], ['D32.2', 'sa32'], ['D32.3', 'ba32'], ['D32.4', 's16'], ['D32.5', 's16'], ['D32.6', 's16'], ['D32.7', 's16'],
  ['D32.8', 'u16'], ['D32.9', 's8'], ['D32.10', 'u8'], ['D32.11', 'u8'], ['D32.12', 'u16'], ['D32.13', 'u16'], ['D32.14', 'u8'],
  ['D32.15', 'u16'], ['D32.16', 'u8'], ['D32.17', 'u32'], ['D32.18', 's8'],
];
const SIZE = { u8: 1, s8: 1, u16: 2, s16: 2, u32: 4, s32: 4, ba32: 4, sa32: 4, ba16: 2, sa16: 2, b16: 2 };
const MANDATORY_DWELL = ['D2', 'D3', 'D4', 'D5', 'D6', 'D7', 'D8', 'D9', 'D24', 'D25', 'D26', 'D27'];

// ---------------------------------------------------------------- decoding

/**
 * Decodes the packet at `at`. `limit` is where its bytes end at the latest: the datagram's end, or the file's.
 * Returns { at, size, edition, header, segments, problems }; `size` is P2, or the bytes left when P2 cannot be used.
 */
export function decodePacket(buf, at = 0, limit = buf.length) {
  const problems = [];
  const problem = (code, clause, text) => problems.push({ code, clause, text });
  const left = limit - at;
  if (left < 32) {
    problem('P.short', 'A 3.1', `${left} bytes, a packet header has 32`);
    return { at, size: left, edition: '?', header: {}, segments: [], problems };
  }
  const r = new Reader(buf, at, limit);
  const header = {
    P1: text(r.bytes(2)), P2: r.u32(), P3: text(r.bytes(2)), P4: r.u8(), P5: text(r.bytes(2)), P6: r.u16(), P7: r.u8(),
    P8: text(r.bytes(10)), P9: r.u32(), P10: r.u32(),
  };
  const edition = /^[4-9]/.test(header.P1) ? 'A' : '3';
  if (!/^[0-9]{2}$/.test(header.P1)) problem('P1.form', 'A 3.1.1', `P1 "${header.P1}" is not two digits`);
  let size = header.P2;
  if (header.P2 < 32) {
    problem('P2.small', 'A 3.1.2', `P2 ${header.P2} is below the header's 32 bytes`);
    size = left;
  } else if (header.P2 > left) {
    problem('P2.beyond', 'A 3.1.2', `P2 ${header.P2} is more than the ${left} bytes there are`);
    size = left;
  }
  checkAlpha(problem, 'P3', header.P3, buf.subarray(at + 6, at + 8), 'A 3.1.3');
  if (header.P3.trim().length !== 2) problem('P3.form', 'A 3.1.3', `P3 "${header.P3}" is not a digraph`);
  if (header.P4 < 1 || header.P4 > 5) problem('P4.value', 'A Table 3-2', `P4 ${header.P4} is not 1 to 5`);
  checkAlpha(problem, 'P5', header.P5, buf.subarray(at + 9, at + 11), 'A 3.1.5');
  if (!ENUMS.exercise[edition].includes(header.P7)) problem('P7.value', 'A Table 3-5', `P7 ${header.P7} is reserved`);
  checkAlpha(problem, 'P8', header.P8, buf.subarray(at + 14, at + 24), 'A 3.1.8');
  if (header.P8.trim() === '') problem('P8.empty', 'A 3.1.8', 'P8 is all spaces');

  const segments = [];
  const end = at + size;
  let s = at + 32;
  while (s < end) {
    if (end - s < 5) {
      problem('S.short', 'A 3.2', `${end - s} bytes after the last segment, a segment header has 5`);
      break;
    }
    const type = buf[s];
    const segSize = buf.readUInt32BE(s + 1);
    if (segSize < 5 || s + segSize > end) {
      problem('S2.size', 'A 3.2.2', `segment type ${type} at ${s - at}: S2 ${segSize} does not fit the packet's ${end - s} bytes left`);
      break;
    }
    const segment = { type, size: segSize, name: SEGMENT_NAMES[type] ?? `type${type}`, fields: {}, problems: [] };
    const sp = (code, clause, t) => segment.problems.push({ code, clause, text: t });
    try {
      decodeSegment(segment, new Reader(buf, s + 5, s + segSize), edition, sp);
    } catch (e) {
      if (!(e instanceof RangeError)) throw e;
      sp(`${segment.name}.truncated`, 'A 3.2.2', `the segment's fields do not fit its S2 ${segSize}: ${e.message}`);
    }
    segments.push(segment);
    s += segSize;
  }
  const carries = segments.some((g) => g.type === 2 || g.type === 3 || g.type === 4);
  if (edition === 'A') {
    if (!carries && header.P10 !== 0) problem('P10.withoutDwell', 'A 3.1.10', `P10 ${header.P10} in a packet without a dwell or HRR segment (Edition A: shall be 0)`);
    if (carries && header.P10 === 0) problem('P10.zeroWithDwell', 'A 3.1.10', 'P10 0 in a packet with a dwell or HRR segment');
  } else if (carries && header.P10 === 0) {
    problem('P10.zeroWithDwell', '3: 2.1.10', 'P10 0 in a packet with a dwell or HRR segment');
  }
  if (segments.length === 0 && problems.length === 0) problem('P.empty', 'A 2.1', 'a packet without a segment');
  return { at, size, edition, header, segments, problems };
}

/** Decodes packets back to back, as a file or a TCP stream holds them. */
export function decodeStream(buf) {
  const packets = [];
  for (let at = 0; at < buf.length;) {
    const p = decodePacket(buf, at, buf.length);
    packets.push(p);
    if (p.size < 32) break;
    at += p.size;
  }
  return packets;
}

function text(bytes) {
  return Buffer.from(bytes).toString('latin1');
}

/** A: left-justified, space filled, Basic Character Set only (A 2.3, Annex A). */
function checkAlpha(problem, id, value, bytes, clause) {
  for (const b of bytes) {
    if (!((b >= 0x20 && b <= 0x7e) || b === 0x0a || b === 0x0c || b === 0x0d)) {
      problem(`${id}.charset`, 'A Annex A', `${id} has byte 0x${pad(b.toString(16), 2)}, outside the Basic Character Set`);
      return;
    }
  }
  if (value.trim() !== '' && value.startsWith(' ')) problem(`${id}.justify`, clause, `${id} "${value}" is not left-justified`);
}

function alpha(r, n, id, sp, clause) {
  const bytes = r.bytes(n);
  const value = text(bytes);
  checkAlpha(sp, id, value, bytes, clause);
  return value;
}

function exact(segment, r, sp, body) {
  if (segment.size !== body + 5) sp(`${segment.name}.size`, 'A 3.2.2', `S2 ${segment.size}, a ${segment.name} segment is ${body + 5} (5 + ${body})`);
}

function inEnum(sp, edition, which, id, value, clause) {
  if (!ENUMS[which][edition].includes(value)) {
    sp(`${id}.value`, clause, `${id} ${value} is not a value of the edition's table (${which})`);
  }
}

function area(r) {
  const corners = [];
  for (let i = 0; i < 4; i++) corners.push([r.sa32(), r.ba32()]);
  return corners;
}

/** Whether the four corners, latitude and longitude, go clockwise round a convex quadrilateral (A 3.7.6). */
export function clockwiseConvex(corners) {
  const p = corners.map(([lat, lon]) => [((lon + 540) % 360) - 180, lat]);
  let sign = 0;
  for (let i = 0; i < 4; i++) {
    const [a, b, c] = [p[i], p[(i + 1) % 4], p[(i + 2) % 4]];
    const cross = (b[0] - a[0]) * (c[1] - b[1]) - (b[1] - a[1]) * (c[0] - b[0]);
    if (cross === 0) continue;
    if (sign === 0) sign = Math.sign(cross);
    else if (Math.sign(cross) !== sign) return { convex: false, clockwise: false };
  }
  return { convex: sign !== 0, clockwise: sign < 0 };
}

function decodeSegment(segment, r, edition, sp) {
  const f = segment.fields;
  switch (segment.type) {
    case 1: { // mission, A 3.3
      exact(segment, r, sp, 39);
      f.M1 = alpha(r, 12, 'M1', sp, 'A 3.3.1');
      f.M2 = alpha(r, 12, 'M2', sp, 'A 3.3.2');
      f.M3 = r.u8();
      f.M4 = alpha(r, 10, 'M4', sp, 'A 3.3.4');
      f.M5 = r.u16();
      f.M6 = r.u8();
      f.M7 = r.u8();
      inEnum(sp, edition, 'platformType', 'M3', f.M3, 'A Table 3-8');
      const day = new Date(Date.UTC(f.M5, f.M6 - 1, f.M7));
      if (f.M6 < 1 || f.M6 > 12 || f.M7 < 1 || f.M7 > 31 || day.getUTCDate() !== f.M7 || f.M5 < 1970 || f.M5 > 2100) {
        sp('M5.date', 'A 3.3.5', `the reference time ${f.M5}-${f.M6}-${f.M7} is no calendar day`);
      }
      break;
    }
    case 2:
      decodeDwell(segment, r, edition, sp);
      break;
    case 3: { // HRR, A 3.5: its mask and the fields it shares with the dwell; the rest is not decoded
      const mask = r.bytes(5);
      f.H1 = Buffer.from(mask).toString('hex');
      f.H2 = r.u16();
      f.H3 = r.u16();
      f.H4 = r.u8();
      segment.notDecoded = true;
      break;
    }
    case 5: { // job definition, A 3.7
      exact(segment, r, sp, 68);
      f.J1 = r.u32();
      f.J2 = r.u8();
      f.J3 = alpha(r, 6, 'J3', sp, 'A 3.7.3');
      f.J4 = r.u8();
      f.J5 = r.u8();
      f.area = area(r);
      f.J14 = r.u8();
      f.J15 = r.u16();
      f.J16 = r.u16();
      f.J17 = r.u16();
      f.J18 = r.u16();
      f.J19 = r.u8();
      f.J20 = r.u16();
      f.J21 = r.u16();
      f.J22 = r.ba16();
      f.J23 = r.u16();
      f.J24 = r.u8();
      f.J25 = r.u8();
      f.J26 = r.u8();
      f.J27 = r.u8();
      f.J28 = r.u8();
      if (f.J1 === 0) sp('J1.zero', 'A 3.7.1', 'J1 0: a job id is 1 or more');
      inEnum(sp, edition, 'sensorType', 'J2', f.J2, 'A Table 3-15');
      if (f.J4 & 0xf8) sp('J4.reserved', 'A 3.7.4', `J4 0x${f.J4.toString(16)} sets reserved bits`);
      if (!((f.J5 >= 1 && f.J5 <= 99) || f.J5 === 255)) sp('J5.value', 'A 3.7.5', `J5 ${f.J5} is not 1 to 99 or 255`);
      const shape = clockwiseConvex(f.area);
      f.areaConvex = shape.convex;
      f.areaClockwise = shape.clockwise;
      if (!shape.convex) sp('J6.convex', 'A 3.7.6', 'the bounding area is not a convex quadrilateral');
      else if (!shape.clockwise) sp('J6.order', 'A 3.7.6', 'the bounding area\'s corners do not go clockwise');
      inEnum(sp, edition, 'radarMode', 'J14', f.J14, 'A Table 3-16');
      if (f.J19 > 180 && f.J19 !== 255) sp('J19.value', 'A 3.7.19', `J19 ${f.J19} is not 0 to 180 or 255`);
      if (f.J25 > 100 && f.J25 !== 255) sp('J25.value', 'A 3.7.25', `J25 ${f.J25} is not 0 to 100 or 255`);
      inEnum(sp, edition, 'terrainModel', 'J27', f.J27, 'A Table 3-17');
      inEnum(sp, edition, 'geoidModel', 'J28', f.J28, 'A Table 3-18');
      break;
    }
    case 6: { // free text, A 3.8
      f.F1 = alpha(r, 10, 'F1', sp, 'A 3.8.1');
      f.F2 = alpha(r, 10, 'F2', sp, 'A 3.8.2');
      f.F3length = r.left();
      if (f.F3length < 1) sp('F3.empty', 'A 3.8.3', 'a free text without text');
      r.bytes(r.left());
      break;
    }
    case 10: { // test and status, A 3.12
      exact(segment, r, sp, 14);
      f.T1 = r.u32();
      f.T2 = r.u16();
      f.T3 = r.u16();
      f.T4 = r.u32();
      f.T5 = r.u8();
      f.T6 = r.u8();
      break;
    }
    case 12: { // processing history, A 3.14
      f.C1 = r.u8();
      f.C2 = alpha(r, 2, 'C2', sp, 'A 3.14.2');
      f.C3 = alpha(r, 10, 'C3', sp, 'A 3.14.3');
      f.C4 = r.u32();
      f.C5 = r.u32();
      exact(segment, r, sp, 21 + 23 * f.C1);
      f.records = [];
      for (let i = 0; i < f.C1; i++) {
        f.records.push({ sequence: r.u8(), nationality: text(r.bytes(2)), platform: text(r.bytes(10)), mission: r.u32(), job: r.u32(), performed: r.u16() });
      }
      break;
    }
    case 13: { // platform location, A 3.15
      exact(segment, r, sp, 23);
      f.L1 = r.u32();
      f.L2 = r.sa32();
      f.L3 = r.ba32();
      f.L4 = r.s32();
      f.L5 = r.ba16();
      f.L6 = r.u32();
      f.L7 = r.s8();
      break;
    }
    case 101: { // job request, A 4.1
      exact(segment, r, sp, 79);
      f.R1 = alpha(r, 10, 'R1', sp, 'A 4.1.1');
      f.R2 = alpha(r, 10, 'R2', sp, 'A 4.1.2');
      f.R3 = r.u8();
      f.area = area(r);
      f.R12 = r.u8();
      f.R13 = r.u16();
      f.R14 = r.u16();
      f.start = [r.u16(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8()].join('-');
      f.R21 = r.u16();
      f.R22 = r.u16();
      f.R23 = r.u16();
      f.R24 = r.u8();
      f.R25 = alpha(r, 6, 'R25', sp, 'A 4.1.25');
      f.R26 = r.u8();
      break;
    }
    case 102: { // job acknowledge, A 4.2
      exact(segment, r, sp, 79);
      f.A1 = r.u32();
      f.A2 = alpha(r, 10, 'A2', sp, 'A 4.2.2');
      f.A3 = alpha(r, 10, 'A3', sp, 'A 4.2.3');
      f.A4 = r.u8();
      f.A5 = alpha(r, 6, 'A5', sp, 'A 4.2.5');
      f.A6 = r.u8();
      f.area = area(r);
      f.A15 = r.u8();
      f.A16 = r.u16();
      f.A17 = r.u16();
      f.A18 = r.u8();
      f.start = [r.u16(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8()].join('-');
      f.A25 = alpha(r, 2, 'A25', sp, 'A 4.2.25');
      inEnum(sp, edition, 'requestStatus', 'A18', f.A18, 'A Table 4-2');
      break;
    }
    default: {
      const reserved = [4, 7, 8, 9, 11].includes(segment.type) || (segment.type >= 14 && segment.type <= 100) || (segment.type >= 103 && segment.type <= 127);
      if (reserved) sp('S1.reserved', 'A Table 3-6', `segment type ${segment.type} is reserved`);
      segment.notDecoded = true;
      return;
    }
  }
  if (!segment.notDecoded && r.left() !== 0) sp(`${segment.name}.extra`, 'A 3.2.2', `${r.left()} bytes after the segment's last field`);
}

function decodeDwell(segment, r, edition, sp) {
  const f = segment.fields;
  const mask = r.bytes(8);
  f.D1 = Buffer.from(mask).toString('hex').toUpperCase();
  const bit = (i) => (mask[i >> 3] >> (7 - (i & 7))) & 1;
  const has = {};
  DWELL_FIELDS.forEach(([id], i) => { has[id] = bit(i) === 1; });
  REPORT_FIELDS.forEach(([id], i) => { has[id] = bit(30 + i) === 1; });
  if (mask[6] !== 0 || mask[7] !== 0) sp('D1.spare', 'A 3.4.1', `the mask's spare bytes are 0x${pad(mask[6].toString(16), 2)}${pad(mask[7].toString(16), 2)}, not 0`);
  for (const id of MANDATORY_DWELL) {
    if (!has[id]) sp('D1.mandatory', 'A Table 3-9', `the mask leaves out the mandatory ${id}`);
  }
  const together = (ids, clause) => {
    const present = ids.filter((id) => has[id]);
    if (present.length !== 0 && present.length !== ids.length) sp(`${ids[0]}.together`, clause, `${ids.join(', ')} go together; only ${present.join(', ')} are there`);
  };
  together(['D10', 'D11'], 'A 3.4.10');
  together(['D12', 'D13', 'D14'], 'A 3.4.12');
  together(['D15', 'D16', 'D17'], 'A 3.4.15');
  together(['D18', 'D19', 'D20'], 'A 3.4.18');
  together(['D21', 'D22', 'D23'], 'A 3.4.21');
  together(['D32.2', 'D32.3'], 'A 3.4.32.2');
  together(['D32.4', 'D32.5'], 'A 3.4.32.4');
  together(['D32.7', 'D32.8'], 'A 3.4.32.7');
  // "shall be sent with fields D32.13, D32.14, and D32.15": read as all four or none, as a validator and the recordings do
  together(['D32.12', 'D32.13', 'D32.14', 'D32.15'], 'A 3.4.32.12');
  together(['D32.16', 'D32.17'], 'A 3.4.32.16');
  for (const [id, how] of DWELL_FIELDS) {
    if (has[id]) f[id] = r[how]();
  }
  const count = f.D5 ?? 0;
  const reportBits = REPORT_FIELDS.filter(([id]) => has[id]).map(([id]) => id);
  f.reportFields = reportBits.join(' ');
  if (f.D4 !== undefined && f.D4 > 1) sp('D4.value', 'A 3.4.4', `D4 ${f.D4} is not 0 or 1`);
  if (count > 0) {
    if (has['D32.2'] && has['D32.4']) sp('D32.position', 'A 3.4.32.2', 'both the full and the delta position are announced');
    if (!has['D32.2'] && !has['D32.4']) sp('D32.position', 'A 3.4.32.2', 'the reports have no position');
    if (has['D32.4'] !== has['D10']) sp('D10.withDeltas', 'A 3.4.10', 'the scale factors D10, D11 go exactly with the delta positions D32.4, D32.5');
    if (['D32.12', 'D32.13', 'D32.14', 'D32.15'].some((id) => has[id]) && !has.D12) {
      sp('D32.12.needsD12', 'A 3.4.32.12', 'report errors D32.12 to D32.15 without the sensor position errors D12 to D14');
    }
    if (has['D32.14'] && !has['D32.6']) sp('D32.14.needsD32.6', 'A 3.4.32.14', 'a height error without the height');
    if (has['D32.15'] && !has['D32.7']) sp('D32.15.needsD32.7', 'A 3.4.32.15', 'a radial velocity error without the radial velocity');
  } else if (reportBits.length > 0 && edition !== 'A') {
    sp('D1.reportBitsWithoutReports', '3: 2.4.1', 'report bits in the mask with D5 0 (Edition A allows it, Edition 3 does not say so)');
  }
  const reportSize = REPORT_FIELDS.filter(([id]) => has[id]).reduce((n, [, how]) => n + SIZE[how], 0);
  f.reportSize = reportSize;
  const expected = count * reportSize;
  if (r.left() !== expected) {
    sp('D5.count', 'A 3.4.5', `D5 ${count} reports of ${reportSize} bytes are ${expected} bytes, the segment has ${r.left()} after its body`);
  }
  segment.reports = [];
  const seen = new Set();
  for (let i = 0; i < count && r.left() >= reportSize && reportSize > 0; i++) {
    const report = {};
    for (const [id, how] of REPORT_FIELDS) {
      if (has[id]) report[id] = r[how]();
    }
    if (report['D32.1'] !== undefined) {
      if (seen.has(report['D32.1'])) sp('D32.1.repeated', 'A 3.4.32.1', `the report index ${report['D32.1']} comes twice in the segment`);
      seen.add(report['D32.1']);
    }
    if (report['D32.10'] !== undefined && !ENUMS.targetClass[edition].includes(report['D32.10'])) {
      sp('D32.10.value', 'A Table 3-11', `D32.10 ${report['D32.10']} is reserved in the packet's edition`);
    }
    if (report['D32.11'] !== undefined && report['D32.11'] > 100) sp('D32.11.value', 'A 3.4.32.11', `D32.11 ${report['D32.11']} is over 100 %`);
    segment.reports.push(report);
  }
  r.bytes(r.left()); // counted above
}

// ---------------------------------------------------------------- reading files and captures

/**
 * The packets of a file, each with the datagram it came in when the file has datagrams:
 * `.pcap`, `.pcapng` (UDP over IPv4), `.jsonl` (this tool's own capture, one `{"t": ms, "hex": "…"}` a line),
 * anything else as packets back to back.
 * Returns { kind, packets: [{...decoded, datagram?: { index, length, time }}], notes }.
 */
export function readPackets(name, buf) {
  const lower = name.toLowerCase();
  const notes = {};
  const note = (k) => { notes[k] = (notes[k] ?? 0) + 1; };
  let datagrams = null;
  if (lower.endsWith('.pcap')) datagrams = pcap(buf, note);
  else if (lower.endsWith('.pcapng')) datagrams = pcapng(buf, note);
  else if (lower.endsWith('.jsonl')) {
    datagrams = buf.toString('utf8').split('\n').filter((l) => l.trim()).map((l) => JSON.parse(l)).map((d) => ({ time: d.t, payload: Buffer.from(d.hex, 'hex') }));
  }
  if (datagrams === null) return { kind: 'stream', packets: decodeStream(buf), notes };
  const packets = [];
  datagrams.forEach((d, index) => {
    let at = 0;
    let first = true;
    while (at < d.payload.length) {
      const p = decodePacket(d.payload, at, d.payload.length);
      p.datagram = { index, length: d.payload.length, time: d.time, first };
      if (first && p.header.P2 !== undefined && p.header.P2 !== d.payload.length && !d.fragment) {
        p.problems.push({ code: 'P2.datagram', clause: 'A 3.1.2', text: `P2 ${p.header.P2} in a datagram of ${d.payload.length} bytes` });
      }
      packets.push(p);
      first = false;
      if (p.size < 32) break;
      at += p.size;
    }
  });
  return { kind: 'datagrams', packets, notes };
}

function udp(frame, link, time, note) {
  let off;
  if (link === 1) {
    let type = frame.readUInt16BE(12);
    off = 14;
    while (type === 0x8100 || type === 0x88a8) { type = frame.readUInt16BE(off + 2); off += 4; }
    if (type !== 0x0800) { note('not IPv4'); return null; }
  } else if (link === 113) {
    off = 16;
    if (frame.readUInt16BE(14) !== 0x0800) { note('not IPv4'); return null; }
  } else if (link === 101 || link === 228) off = 0;
  else if (link === 0) off = 4;
  else { note(`link type ${link}`); return null; }
  if (frame[off + 9] !== 17) { note(`IP protocol ${frame[off + 9]}`); return null; }
  const flags = frame.readUInt16BE(off + 6);
  if ((flags & 0x1fff) !== 0) { note('later IP fragment (not reassembled)'); return null; }
  const fragment = (flags & 0x2000) !== 0;
  if (fragment) note('first IP fragment (datagram cut)');
  const u = off + (frame[off] & 0x0f) * 4;
  const length = frame.readUInt16BE(u + 4) - 8;
  const payload = frame.subarray(u + 8, fragment ? frame.length : Math.min(frame.length, u + 8 + length));
  return { time, payload, fragment, port: frame.readUInt16BE(u + 2) };
}

function pcap(buf, note) {
  const magic = buf.readUInt32LE(0);
  const le = magic === 0xa1b2c3d4 || magic === 0xa1b23c4d;
  const nanos = (le ? magic : buf.readUInt32BE(0)) === 0xa1b23c4d;
  const u32 = (o) => (le ? buf.readUInt32LE(o) : buf.readUInt32BE(o));
  const link = u32(20) & 0xffff;
  const out = [];
  for (let at = 24; at + 16 <= buf.length;) {
    const length = u32(at + 8);
    const time = u32(at) * 1000 + u32(at + 4) / (nanos ? 1e6 : 1e3);
    const d = udp(buf.subarray(at + 16, at + 16 + length), link, time, note);
    if (d) out.push(d);
    at += 16 + length;
  }
  return out;
}

function pcapng(buf, note) {
  let le = true;
  const links = [];
  const out = [];
  for (let at = 0; at + 12 <= buf.length;) {
    if (buf.readUInt32LE(at) === 0x0a0d0d0a) le = buf.readUInt32LE(at + 8) === 0x1a2b3c4d;
    const u32 = (o) => (le ? buf.readUInt32LE(o) : buf.readUInt32BE(o));
    const u16 = (o) => (le ? buf.readUInt16LE(o) : buf.readUInt16BE(o));
    const type = u32(at);
    const length = u32(at + 4);
    if (length < 12) break;
    if (type === 1) links.push(u16(at + 8));
    else if (type === 6) {
      // The timestamp's unit is the interface's (microseconds by default); only differences are used.
      const time = (u32(at + 12) * 4294967296 + u32(at + 16)) / 1000;
      const d = udp(buf.subarray(at + 28, at + 28 + u32(at + 20)), links[u32(at + 8)], time, note);
      if (d) out.push(d);
    } else if (type === 3) {
      const d = udp(buf.subarray(at + 12, at + length - 4), links[0], null, note);
      if (d) out.push(d);
    }
    at += length;
  }
  return out;
}
