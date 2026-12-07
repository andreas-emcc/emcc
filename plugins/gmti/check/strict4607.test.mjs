// The strict STANAG 4607 decoder (strict4607.mjs) and what gmti sends (out-vectors.json, pinned byte for byte by
// the Java OutVectorsTest): M10, output conformance. Every vector here is synthetic; nothing comes from a recording.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { VALUE, clockwiseConvex, decodePacket, decodeStream, readPackets } from './strict4607.mjs';
import { profile } from './compare4607.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const vectors = JSON.parse(readFileSync(join(here, 'out-vectors.json'), 'utf8'));
const packetsOf = (edition) => vectors.cases.find((c) => c.edition === edition).packets.map((hex) => Buffer.from(hex, 'hex'));
const ED3 = packetsOf('edition-3');
const ED4 = packetsOf('edition-4');
// What each of the eight packets holds, in the order sent
const [MISSION, JOB, MOVING, STILL, EMPTY, MISSION_AGAIN, JOB_AGAIN, NEXT_REVISIT] = [0, 1, 2, 3, 4, 5, 6, 7];

const codes = (packet) => [...packet.problems, ...packet.segments.flatMap((s) => s.problems)].map((q) => q.code);
const changed = (buffer, change) => {
  const copy = Buffer.from(buffer);
  change(copy);
  return copy;
};
const near = (actual, expected, tolerance, what) => assert.ok(Math.abs(actual - expected) <= tolerance, `${what}: ${actual}, expected ${expected}`);

test('the format\'s number types, by the standard\'s own examples (Annex C-4)', () => {
  near(VALUE.ba16(0x591c), 125.31006, 1e-5, 'BA16 0x591C');
  near(VALUE.sa16(0xce66), -34.876099, 1e-6, 'SA16 0xCE66, two\'s complement');
  assert.equal(VALUE.sa32(0x80000000), -90);
  assert.equal(VALUE.sa32(0x40000000), 45);
  assert.ok(VALUE.ba32(0xffffffff) < 360 && VALUE.ba32(0xffffffff) > 359.9999999);
  assert.equal(VALUE.ba32(0x80000000), 180);
  assert.equal(VALUE.b16(0x0080), 1);
  assert.equal(VALUE.b16(0x8140), -2.5, 'B16 is sign and magnitude');
  assert.equal(VALUE.b16(0x7fff), 255.9921875);
});

test('what gmti sends is STANAG 4607 to the strict decoder: no departure in either edition', () => {
  for (const [edition, packets] of [['edition-3', ED3], ['edition-4', ED4]]) {
    assert.equal(packets.length, 8);
    packets.forEach((buffer, i) => {
      const p = decodePacket(buffer);
      assert.deepEqual(codes(p), [], `${edition}, packet ${i}`);
      assert.equal(p.size, buffer.length, 'P2 is the packet\'s size');
      assert.equal(p.segments.length, 1, 'one segment per packet');
    });
    assert.deepEqual(packets.map((b) => decodePacket(b).segments[0].name),
      ['mission', 'jobDefinition', 'dwell', 'dwell', 'dwell', 'mission', 'jobDefinition', 'dwell'],
      'the mission and the job definition first; both again before the next revisit, 10 s later');
  }
});

test('the editions differ in P1 and in P10 of a packet without a dwell, and in nothing else', () => {
  assert.deepEqual(ED3.map((b) => decodePacket(b).header.P1), Array(8).fill('30'));
  assert.deepEqual(ED4.map((b) => decodePacket(b).header.P1), Array(8).fill('41'));
  assert.deepEqual(ED3.map((b) => decodePacket(b).header.P10), [1, 1, 1, 1, 1, 1, 1, 1], 'Edition 3: the job in every packet');
  assert.deepEqual(ED4.map((b) => decodePacket(b).header.P10), [0, 0, 1, 1, 1, 0, 0, 1], 'Edition A: 0 without a dwell (3.1.10)');
  ED3.forEach((b, i) => {
    assert.deepEqual(b.subarray(2, 28), ED4[i].subarray(2, 28), `packet ${i}: P2 to P9`);
    assert.deepEqual(b.subarray(32), ED4[i].subarray(32), `packet ${i}: the segment`);
  });
});

test('the fields read back as the scene: south and west, latitude before longitude, the units of each field', () => {
  const header = decodePacket(ED3[MISSION]).header;
  assert.deepEqual([header.P3, header.P4, header.P5, header.P6, header.P7, header.P8], ['XN', 5, 'XN', 0, 129, 'Radar 1   ']);
  const mission = decodePacket(ED3[MISSION]).segments[0].fields;
  assert.deepEqual([mission.M1, mission.M3, mission.M5, mission.M6, mission.M7], ['ATO-1       ', 255, 2026, 1, 12]);

  const job = decodePacket(ED3[JOB]).segments[0].fields;
  assert.deepEqual([job.J1, job.J2, job.J4, job.J5, job.J14, job.J15, job.J27, job.J28], [1, 255, 0, 1, 1, 100, 0, 0]);
  assert.ok(job.areaConvex && job.areaClockwise, 'the bounding area: convex, clockwise');

  const dwell = decodePacket(ED3[MOVING]).segments[0];
  const d = dwell.fields;
  assert.deepEqual([d.D2, d.D3, d.D4, d.D5, d.D6], [3, 0, 0, 1, 36_000_250], 'revisit 3, dwell 0, 10:00:00.250 as ms of the day');
  near(d.D7, -22.9068, 1e-6, 'D7, south negative');
  near(d.D8, 360 - 43.1729, 1e-6, 'D8, west as degrees east');
  assert.equal(d.D9, 123_450, 'D9 in cm');
  assert.deepEqual([d.D12, d.D13, d.D14], [0, 0, 0]);
  near(d.D15, 45, 0.01, 'D15');
  assert.equal(d.D16, 120_000, 'D16 in mm/s');
  near(d.D21, 45, 0.01, 'D21: the platform heads the way it moves');
  assert.deepEqual([d.D22, d.D23], [0, 0], 'level: emcc holds no pitch and no roll');
  assert.equal(d.D26, 20, 'D26: half of 40 km, in km');
  near(d.D27, 15, 0.01, 'D27: half of 30°');
  const [report] = dwell.reports;
  assert.equal(report['D32.1'], 0);
  assert.ok(report['D32.2'] < d.D7 && report['D32.3'] < d.D8, 'the target lies south-west of the radar');
  assert.deepEqual([report['D32.6'], report['D32.7'], report['D32.8'], report['D32.10'], report['D32.11'], report['D32.12'], report['D32.13'],
    report['D32.14'], report['D32.15']],
  [12, -1500, 65_535, 130, 100, 2000, 500, 0, 0],
  'height m, radial velocity cm/s towards the radar, no aliasing, wheeled simulated, 100 %, 20 m, 50 m, and the two the simulator does not state');
  assert.equal(decodePacket(ED3[STILL]).segments[0].fields.reportFields, 'D32.1 D32.2 D32.3 D32.10 D32.11',
    'no speed: neither D32.7 nor D32.8, so no D32.15, so none of the four uncertainties');

  // The job's area holds its dwells' area centre
  const lats = job.area.map((c) => c[0]);
  const lons = job.area.map((c) => c[1]);
  assert.ok(d.D24 > Math.min(...lats) && d.D24 < Math.max(...lats) && d.D25 > Math.min(...lons) && d.D25 < Math.max(...lons));
});

test('a sensor\'s dwells keep one mask but for the report bits; an empty dwell announces no report', () => {
  const masks = [MOVING, STILL, EMPTY, NEXT_REVISIT].map((i) => decodePacket(ED3[i]).segments[0].fields.D1);
  assert.deepEqual(masks, ['FF3F1FC79DF80000', 'FF3F1FC781800000', 'FF3F1FC400000000', 'FF3F1FC400000000']);
  assert.deepEqual(new Set(masks.map((m) => m.slice(0, 7))).size, 1, 'D2 to D31');
  const last = decodePacket(ED3[EMPTY]).segments[0].fields;
  assert.deepEqual([last.D3, last.D4, last.D5], [1, 1, 0], 'the revisit\'s last dwell, empty');
  assert.deepEqual([decodePacket(ED3[NEXT_REVISIT]).segments[0].fields.D2, decodePacket(ED3[NEXT_REVISIT]).segments[0].fields.D3], [4, 0]);
});

test('a radial velocity without a wrap velocity, as gmti sent before M10, is named (A 3.4.32.7)', () => {
  // The moving target's dwell without D32.8: its mask bit cleared and its two bytes taken out, the sizes following
  const before = Buffer.concat([ED3[MOVING].subarray(0, 118), ED3[MOVING].subarray(120)]);
  before[41] &= ~0x04;
  before.writeUInt32BE(127, 2);
  before.writeUInt32BE(95, 33);
  const p = decodePacket(before);
  assert.deepEqual(codes(p), ['D32.7.together']);
  assert.match(p.segments[0].problems[0].text, /D32\.7, D32\.8 go together/);
  assert.equal(p.segments[0].reports[0]['D32.7'], -1500, 'the rest still reads');
});

test('two of the four uncertainties, as gmti sent until M9.3, is named (A 3.4.32.12)', () => {
  // The moving target's dwell without D32.14 and D32.15: their mask bits cleared and the report's last three bytes taken off
  const before = Buffer.from(ED3[MOVING].subarray(0, 126));
  before[42] &= ~0x18;
  before.writeUInt32BE(126, 2);
  before.writeUInt32BE(94, 33);
  const p = decodePacket(before);
  assert.deepEqual(codes(p), ['D32.12.together']);
  assert.match(p.segments[0].problems[0].text, /D32\.12, D32\.13, D32\.14, D32\.15 go together; only D32\.12, D32\.13 are there/);
  assert.equal(p.segments[0].reports[0]['D32.13'], 500, 'the rest still reads');
});

test('each rule of the packet and the dwell is checked', () => {
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => b.writeUInt32BE(130, 2)))).includes('P2.beyond'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => b.writeUInt32BE(20, 2)))).includes('P2.small'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => { b[43] = 1; }))).includes('D1.spare'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => b.writeUInt16BE(2, 50)))).includes('D5.count'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => { b[40] &= ~0x40; }))).includes('D1.mandatory'), 'D27 left out');
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => { b[49] = 2; }))).includes('D4.value'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => { b[14] = 0; }))).includes('P8.charset'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => { b[8] = 6; }))).includes('P4.value'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => { b[13] = 3; }))).includes('P7.value'));
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => b.writeUInt32BE(96, 33)))).includes('S2.size') === false, 'a larger S2 that still fits');
  assert.ok(codes(decodePacket(changed(ED3[MOVING], (b) => b.writeUInt32BE(200, 33)))).includes('S2.size'));
  assert.deepEqual(codes(decodePacket(ED3[MOVING].subarray(0, 20))), ['P.short']);
});

test('P10 by edition: 0 with a dwell is wrong in both; a job without a dwell only in Edition A', () => {
  for (const packets of [ED3, ED4]) {
    assert.ok(codes(decodePacket(changed(packets[MOVING], (b) => b.writeUInt32BE(0, 28)))).includes('P10.zeroWithDwell'));
  }
  assert.deepEqual(codes(decodePacket(changed(ED4[MISSION], (b) => b.writeUInt32BE(1, 28)))), ['P10.withoutDwell']);
  assert.deepEqual(codes(decodePacket(changed(ED3[MISSION], (b) => b.writeUInt32BE(0, 28)))), [], 'Edition 3 allows 0 there too');
});

test('the enumerations follow the packet\'s edition', () => {
  assert.deepEqual(codes(decodePacket(changed(ED3[MISSION], (b) => { b[61] = 40; }))), ['M3.value'], 'platform type 40 came with Edition A');
  assert.deepEqual(codes(decodePacket(changed(ED4[MISSION], (b) => { b[61] = 40; }))), []);
  assert.deepEqual(codes(decodePacket(changed(ED3[JOB], (b) => { b[82] = 99; }))), ['J14.value'], 'radar mode 99 is reserved');
  assert.deepEqual(codes(decodePacket(changed(ED3[JOB], (b) => { b[82] = 23; }))), ['J14.value'], 'radar mode 23 came with Edition A');
  assert.deepEqual(codes(decodePacket(changed(ED4[JOB], (b) => { b[82] = 23; }))), []);
  assert.deepEqual(codes(decodePacket(changed(ED3[JOB], (b) => { b[41] = 30; }))), ['J2.value'], 'sensor type 30 came with Edition A');
  // The tagging device: 143 as Edition 3 prints it, reserved in Edition A; the classes 14 to 18 came with Edition A
  assert.deepEqual(codes(decodePacket(changed(ED3[MOVING], (b) => { b[120] = 143; }))), []);
  assert.deepEqual(codes(decodePacket(changed(ED4[MOVING], (b) => { b[120] = 143; }))), ['D32.10.value']);
  assert.deepEqual(codes(decodePacket(changed(ED3[MOVING], (b) => { b[120] = 14; }))), ['D32.10.value']);
  assert.deepEqual(codes(decodePacket(changed(ED4[MOVING], (b) => { b[120] = 14; }))), []);
});

test('a bounding area must go clockwise round a convex quadrilateral (A 3.7.6)', () => {
  const swapped = changed(ED3[JOB], (b) => {
    const cornerB = Buffer.from(b.subarray(58, 66));
    b.copy(b, 58, 74, 82);
    cornerB.copy(b, 74);
  });
  assert.deepEqual(codes(decodePacket(swapped)), ['J6.order'], 'B and D swapped: counter-clockwise');
  assert.deepEqual(clockwiseConvex([[1, 0], [1, 1], [0, 1], [0, 0]]), { convex: true, clockwise: true });
  assert.deepEqual(clockwiseConvex([[1, 0], [0, 1], [1, 1], [0, 0]]), { convex: false, clockwise: false }, 'a bow-tie');
});

test('a datagram holds exactly its packet; packets back to back are a stream', () => {
  const lines = [ED3[MISSION], Buffer.concat([ED3[JOB], Buffer.from([0])])].map((b, i) => JSON.stringify({ t: 1000 + i, hex: b.toString('hex') })).join('\n');
  const read = readPackets('capture.jsonl', Buffer.from(lines));
  assert.equal(read.kind, 'datagrams');
  assert.deepEqual(codes(read.packets[0]), []);
  assert.ok(codes(read.packets[1]).includes('P2.datagram'), 'P2 105 in a datagram of 106 bytes');
  const stream = decodeStream(Buffer.concat(ED3));
  assert.equal(stream.length, 8);
  assert.deepEqual(stream.flatMap(codes), []);
});

test('the profile of a stream says how often the mission and the job definition come', () => {
  const pr = profile('vectors', readPackets('vectors.4607', Buffer.concat(ED3)));
  assert.equal(pr.packets, 8);
  assert.equal(pr.problems.size, 0);
  assert.equal(String(pr.dists.get('packet: segments (types in order)')), '"2" ×4, "1" ×2, "5" ×2');
  assert.equal(String(pr.dists.get('jobs repeat: dwell segments between')), '3 ×1');
  assert.equal(String(pr.dists.get('missions repeat: packets between')), '5 ×1');
  assert.equal(String(pr.dists.get('dwell: job definition seen before it')), '"yes" ×4');
  assert.equal(String(pr.dists.get('dwell geometry: area centre inside the job\'s bounding area')), '"inside" ×4');
  assert.equal(String(pr.dists.get('report geometry: inside its dwell area')), '"inside" ×2');
});
