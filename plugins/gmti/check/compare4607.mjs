// Compares STANAG 4607 streams field by field with the strict decoder (strict4607.mjs): what gmti sends
// against what other senders send, and both against the standard.
//
//   node compare4607.mjs capture --port 46101 [--group 239.255.46.1 --interface 127.0.0.1] --seconds 90 --out ours.jsonl
//   node compare4607.mjs profile <file or folder>...            what each stream holds, and every departure from the format
//   node compare4607.mjs compare --ours <file> --ref <file or folder>...   the two side by side, differences marked
//   node compare4607.mjs dump <file> [--packets 20] [--from 0]  the packets, field by field
//
// Files: .pcap and .pcapng (UDP), .jsonl (a capture of this tool), anything else as packets back to back.
// It holds no data and writes none but the capture it is asked for; a profile is printed, not stored.
import { createSocket } from 'node:dgram';
import { appendFileSync, readFileSync, readdirSync, statSync, writeFileSync } from 'node:fs';
import { basename, extname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { readPackets } from './strict4607.mjs';

// ---------------------------------------------------------------- distributions

/** The values a field took: counts per value while they are few, and the range of the numbers. */
class Dist {
  constructor() {
    this.n = 0;
    this.values = new Map();
    this.min = Infinity;
    this.max = -Infinity;
    this.overflow = false;
  }
  add(v) {
    this.n++;
    if (typeof v === 'number') {
      if (v < this.min) this.min = v;
      if (v > this.max) this.max = v;
    }
    const key = typeof v === 'number' && !Number.isInteger(v) ? Number(v.toFixed(6)) : v;
    if (this.values.has(key) || this.values.size < 400) this.values.set(key, (this.values.get(key) ?? 0) + 1);
    else this.overflow = true;
  }
  distinct() { return this.overflow ? '400+' : this.values.size; }
  toString(top = 6) {
    if (this.n === 0) return '-';
    const show = (v) => (typeof v === 'string' ? JSON.stringify(v) : String(v));
    const sorted = [...this.values.entries()].sort((a, b) => b[1] - a[1]);
    if (!this.overflow && sorted.length <= top) return sorted.map(([v, c]) => `${show(v)} ×${c}`).join(', ');
    const range = this.min !== Infinity ? `${round(this.min)} … ${round(this.max)}, ` : '';
    return `${range}${this.distinct()} values, most: ${sorted.slice(0, 3).map(([v, c]) => `${show(v)} ×${c}`).join(', ')}`;
  }
  keys() { return new Set(this.values.keys()); }
}
const round = (v) => (Number.isInteger(v) ? v : Number(v.toFixed(5)));

class Dists {
  constructor() { this.map = new Map(); }
  add(key, v) {
    if (v === undefined || v === null) return;
    if (!this.map.has(key)) this.map.set(key, new Dist());
    this.map.get(key).add(v);
  }
}

// ---------------------------------------------------------------- geometry

const RAD = Math.PI / 180;
function distanceKm(lat1, lon1, lat2, lon2) {
  const a = Math.sin((lat2 - lat1) * RAD / 2) ** 2 + Math.cos(lat1 * RAD) * Math.cos(lat2 * RAD) * Math.sin((lon2 - lon1) * RAD / 2) ** 2;
  return 6371.0088 * 2 * Math.asin(Math.min(1, Math.sqrt(a)));
}
function bearing(lat1, lon1, lat2, lon2) {
  const y = Math.sin((lon2 - lon1) * RAD) * Math.cos(lat2 * RAD);
  const x = Math.cos(lat1 * RAD) * Math.sin(lat2 * RAD) - Math.sin(lat1 * RAD) * Math.cos(lat2 * RAD) * Math.cos((lon2 - lon1) * RAD);
  return (Math.atan2(y, x) / RAD + 360) % 360;
}
const turn = (a, b) => Math.abs(((a - b + 540) % 360) - 180);
function inside(corners, lat, lon) {
  const x = ((lon + 540) % 360) - 180;
  let sign = 0;
  for (let i = 0; i < 4; i++) {
    const [aLat, aLon] = corners[i];
    const [bLat, bLon] = corners[(i + 1) % 4];
    const ax = ((aLon + 540) % 360) - 180;
    const bx = ((bLon + 540) % 360) - 180;
    const cross = (bx - ax) * (lat - aLat) - (bLat - aLat) * (x - ax);
    if (cross === 0) continue;
    if (sign === 0) sign = Math.sign(cross);
    else if (Math.sign(cross) !== sign) return false;
  }
  return true;
}

// ---------------------------------------------------------------- the profile of one stream

function profile(name, read) {
  const d = new Dists();
  const problems = new Map();
  const first = [];
  const count = (code, clause, text) => {
    if (!problems.has(code)) problems.set(code, { n: 0, clause, text });
    problems.get(code).n++;
  };
  const state = { missions: new Map(), jobs: new Map(), lastDwell: new Map(), lastD6: null, dwells: 0, packetNo: 0 };
  const since = (kind, key, capture) => {
    const map = state[kind];
    const prev = map.get(key);
    if (prev) {
      d.add(`${kind} repeat: packets between`, state.packetNo - prev.packetNo);
      d.add(`${kind} repeat: dwell segments between`, state.dwells - prev.dwells);
      if (prev.d6 !== null && state.lastD6 !== null) d.add(`${kind} repeat: dwell time between, s`, Math.round((state.lastD6 - prev.d6) / 100) / 10);
      if (capture != null && prev.capture != null) d.add(`${kind} repeat: capture time between, s`, Math.round((capture - prev.capture) / 100) / 10);
    }
    map.set(key, { packetNo: state.packetNo, dwells: state.dwells, d6: state.lastD6, capture });
  };

  let datagramIndex = -1;
  let inDatagram = 0;
  for (const p of read.packets) {
    state.packetNo++;
    const h = p.header;
    const composition = p.segments.map((s) => s.type).join('+') || 'none';
    if (first.length < 14) first.push(composition);
    d.add('packet: segments (types in order)', composition);
    d.add('packet: segment count', p.segments.length);
    d.add('packet: size P2', h.P2);
    for (const q of p.problems) count(q.code, q.clause, q.text);
    for (const id of ['P1', 'P3', 'P4', 'P5', 'P6', 'P7', 'P8', 'P9']) d.add(`header ${id}`, h[id]);
    d.add(`header P10 with ${composition.includes('2') && /(^|\+)2(\+|$)/.test(composition) ? 'a dwell' : `segments ${composition}`}`, h.P10 === 0 ? '0' : 'a job id');
    if (p.datagram) {
      if (p.datagram.index !== datagramIndex) {
        if (datagramIndex >= 0) d.add('datagram: packets in it', inDatagram);
        datagramIndex = p.datagram.index;
        inDatagram = 0;
        d.add('datagram: bytes', p.datagram.length);
        d.add('datagram: over 1472 bytes (one Ethernet frame)', p.datagram.length > 1472 ? 'yes' : 'no');
      }
      inDatagram++;
    }
    const capture = p.datagram?.time ?? null;
    const platform = `${h.P8}/${h.P9}`;
    for (const s of p.segments) {
      for (const q of s.problems) count(q.code, q.clause, q.text);
      const f = s.fields;
      d.add(`${s.name}: segment size S2`, s.size);
      if (s.type === 1) {
        since('missions', platform, capture);
        for (const id of ['M1', 'M2', 'M3', 'M4']) d.add(`mission ${id}`, f[id]);
        d.add('mission M5-M7 reference day', `${f.M5}-${f.M6}-${f.M7}`);
        state.missions.get(platform).day = Date.UTC(f.M5, f.M6 - 1, f.M7);
        d.add('mission: P10', h.P10 === 0 ? '0' : 'a job id');
      } else if (s.type === 5) {
        const key = `${platform}/${f.J1}`;
        since('jobs', key, capture);
        state.jobs.get(key).area = f.area;
        for (const id of ['J2', 'J3', 'J4', 'J5', 'J14', 'J15', 'J16', 'J17', 'J18', 'J19', 'J20', 'J21', 'J22', 'J23', 'J24', 'J25', 'J26', 'J27', 'J28']) d.add(`job ${id}`, f[id]);
        d.add('job J1', f.J1);
        d.add('job: bounding area clockwise and convex', `${f.areaClockwise ? 'clockwise' : 'not clockwise'}, ${f.areaConvex ? 'convex' : 'not convex'}`);
        const lats = f.area.map((c) => c[0]);
        const lons = f.area.map((c) => c[1]);
        d.add('job: bounding area height, km', distanceKm(Math.min(...lats), lons[0], Math.max(...lats), lons[0]));
        d.add('job: P10 against J1', h.P10 === f.J1 ? 'P10 = J1' : h.P10 === 0 ? 'P10 0' : 'P10 another job');
      } else if (s.type === 2) {
        state.dwells++;
        dwell(d, state, h, s, platform, capture);
      } else if (!s.notDecoded) {
        for (const [id, v] of Object.entries(f)) {
          if (typeof v === 'number' || typeof v === 'string') d.add(`${s.name} ${id}`, v);
        }
        d.add(`${s.name}: P10`, h.P10 === 0 ? '0' : 'a job id');
      }
    }
  }
  if (datagramIndex >= 0) d.add('datagram: packets in it', inDatagram);
  return { name, kind: read.kind, packets: read.packets.length, notes: read.notes, dists: d.map, problems, first };
}

function dwell(d, state, h, s, platform, capture) {
  const f = s.fields;
  d.add('dwell D1 existence mask', f.D1);
  d.add('dwell: report fields announced', f.reportFields || 'none');
  d.add('dwell: report size, bytes', f.reportSize);
  for (const id of ['D2', 'D3', 'D4', 'D5', 'D6', 'D9', 'D12', 'D13', 'D14', 'D15', 'D16', 'D17', 'D18', 'D19', 'D20', 'D21', 'D22', 'D23', 'D26', 'D27', 'D28', 'D29', 'D30', 'D31']) {
    d.add(`dwell ${id}`, f[id]);
  }
  if (f.D6 !== undefined) {
    d.add('dwell: D6 beyond one day (86 400 000 ms)', f.D6 >= 86_400_000 ? 'yes' : 'no');
    const mission = state.missions.get(platform);
    d.add('dwell: mission segment seen before it', mission ? 'yes' : 'no');
    if (mission?.day !== undefined && capture != null && capture > 1e12) {
      d.add('dwell: its time less the capture time, s', Math.round((mission.day + f.D6 - capture) / 1000));
    }
    state.lastD6 = f.D6;
  }
  const job = state.jobs.get(`${platform}/${h.P10}`);
  d.add('dwell: job definition seen before it', job ? 'yes' : 'no');
  const key = `${platform}/${h.P10}`;
  const prev = state.lastDwell.get(key);
  if (prev && f.D2 !== undefined) {
    const sameDwell = prev.D2 === f.D2 && prev.D3 === f.D3;
    d.add('dwell sequence: D6 step, ms', f.D6 - prev.D6);
    if (sameDwell) d.add('dwell sequence: next segment', 'the same dwell again (D2 and D3 equal)');
    else if (prev.D2 === f.D2) {
      d.add('dwell sequence: next segment', f.D3 === prev.D3 + 1 ? 'same revisit, D3 + 1' : `same revisit, D3 ${f.D3 > prev.D3 ? 'jumps up' : 'goes down'}`);
      d.add('dwell sequence: D4 of the dwell before a D3 step', prev.D4);
    } else {
      d.add('dwell sequence: next segment', `${f.D2 === ((prev.D2 + 1) & 0xffff) ? 'D2 + 1' : f.D2 < prev.D2 ? 'D2 goes down' : 'D2 jumps up'}, D3 ${f.D3 === 0 ? '0' : 'not 0'}`);
      d.add('dwell sequence: D4 of the last dwell before a new revisit', prev.D4);
    }
  }
  state.lastDwell.set(key, { D2: f.D2, D3: f.D3, D4: f.D4, D6: f.D6 });
  if (f.D7 !== undefined && f.D24 !== undefined) {
    const toCentre = distanceKm(f.D7, f.D8, f.D24, f.D25);
    d.add('dwell geometry: sensor to area centre, km', toCentre);
    d.add('dwell geometry: D26 against that distance', f.D26 > toCentre + 0.01 ? 'D26 larger (the near edge is behind the sensor)' : 'D26 within it');
    if (job?.area) d.add('dwell geometry: area centre inside the job\'s bounding area', inside(job.area, f.D24, f.D25) ? 'inside' : 'outside');
    const axis = bearing(f.D7, f.D8, f.D24, f.D25);
    for (const r of s.reports ?? []) {
      let lat = r['D32.2'];
      let lon = r['D32.3'];
      if (lat === undefined && r['D32.4'] !== undefined && f.D10 !== undefined) {
        lat = f.D24 + r['D32.4'] * f.D10;
        lon = f.D25 + r['D32.5'] * f.D11;
      }
      if (lat === undefined) continue;
      const range = distanceKm(f.D7, f.D8, lat, lon);
      const off = turn(bearing(f.D7, f.D8, lat, lon), axis);
      const within = Math.abs(range - toCentre) <= f.D26 * 1.02 + 0.05 && (f.D27 >= 180 || off <= f.D27 * 1.02 + 0.05);
      d.add('report geometry: inside its dwell area', within ? 'inside' : 'outside');
      if (job?.area) d.add('report geometry: inside the job\'s bounding area', inside(job.area, lat, lon) ? 'inside' : 'outside');
    }
  }
  let expected = null;
  for (const r of s.reports ?? []) {
    for (const id of ['D32.6', 'D32.7', 'D32.8', 'D32.9', 'D32.10', 'D32.11', 'D32.12', 'D32.13', 'D32.14', 'D32.15', 'D32.16', 'D32.17', 'D32.18']) d.add(`report ${id}`, r[id]);
    if (r['D32.1'] !== undefined) {
      if (expected === null) d.add('report D32.1: the first index in a segment', r['D32.1'] === 0 ? '0' : 'not 0');
      else d.add('report D32.1: step to the next', r['D32.1'] === expected ? '+1' : 'another step');
      expected = r['D32.1'] + 1;
    }
  }
}

// ---------------------------------------------------------------- output

function files(paths) {
  const out = [];
  const walk = (p) => {
    if (statSync(p).isDirectory()) {
      for (const e of readdirSync(p)) walk(join(p, e));
    } else if (['.4607', '.gmti', '.pcap', '.pcapng', '.jsonl'].includes(extname(p).toLowerCase())) out.push(p);
  };
  paths.forEach(walk);
  return out;
}

function printProfile(pr) {
  console.log(`\n=== ${pr.name}: ${pr.packets} packets (${pr.kind})${Object.keys(pr.notes).length ? ` ${JSON.stringify(pr.notes)}` : ''}`);
  console.log(`  first packets' segments: ${pr.first.join(', ')}`);
  for (const [key, dist] of pr.dists) console.log(`  ${key}: ${dist}`);
  console.log(pr.problems.size === 0 ? '  departures from the format: none' : '  departures from the format:');
  for (const [code, q] of pr.problems) console.log(`    ${code} ×${q.n} (${q.clause}): ${q.text}`);
}

function printCompare(ours, refs) {
  const keys = new Set(ours.dists.keys());
  refs.forEach((r) => r.dists.forEach((_, k) => keys.add(k)));
  console.log(`\nours: ${ours.name} (${ours.packets} packets); against ${refs.length} streams. "≠" marks a value of ours that no other stream has.`);
  for (const key of keys) {
    const mine = ours.dists.get(key);
    const theirs = new Set();
    refs.forEach((r) => r.dists.get(key)?.keys().forEach((v) => theirs.add(v)));
    const odd = mine && [...mine.keys()].some((v) => !theirs.has(v));
    console.log(`\n${odd ? '≠' : ' '} ${key}`);
    console.log(`    ours: ${mine ?? 'absent'}`);
    for (const r of refs) console.log(`    ${r.name}: ${r.dists.get(key) ?? 'absent'}`);
  }
  console.log('\ndepartures from the format, ours:');
  for (const [code, q] of ours.problems) console.log(`    ${code} ×${q.n} (${q.clause}): ${q.text}`);
  for (const r of refs) {
    console.log(`departures from the format, ${r.name}:`);
    for (const [code, q] of r.problems) console.log(`    ${code} ×${q.n} (${q.clause}): ${q.text}`);
  }
}

function dump(file, from, n) {
  const read = readPackets(file, readFileSync(file));
  read.packets.slice(from, from + n).forEach((p, i) => {
    console.log(`\n#${from + i} ${JSON.stringify(p.header)}${p.datagram ? ` datagram ${p.datagram.index} of ${p.datagram.length} bytes` : ''}`);
    for (const q of p.problems) console.log(`  ! ${q.code} (${q.clause}): ${q.text}`);
    for (const s of p.segments) {
      const { reports, ...rest } = { ...s.fields, reports: undefined };
      console.log(`  ${s.name} S2 ${s.size}: ${JSON.stringify(rest)}`);
      (s.reports ?? []).slice(0, 3).forEach((r) => console.log(`    report ${JSON.stringify(r)}`));
      if ((s.reports ?? []).length > 3) console.log(`    … ${s.reports.length - 3} more reports`);
      for (const q of s.problems) console.log(`  ! ${q.code} (${q.clause}): ${q.text}`);
    }
  });
}

function capture(o) {
  const socket = createSocket({ type: 'udp4', reuseAddr: true });
  writeFileSync(o.out, '');
  let n = 0;
  socket.on('message', (m) => {
    appendFileSync(o.out, `${JSON.stringify({ t: Date.now(), hex: m.toString('hex') })}\n`);
    n++;
  });
  socket.bind(Number(o.port), o.group ? undefined : '127.0.0.1', () => {
    if (o.group) socket.addMembership(o.group, o.interface ?? '127.0.0.1');
    console.log(`capturing UDP port ${o.port}${o.group ? ` of ${o.group}` : ''} for ${o.seconds} s into ${o.out}`);
  });
  setTimeout(() => {
    socket.close();
    console.log(`${n} datagrams`);
  }, Number(o.seconds) * 1000);
}

// ---------------------------------------------------------------- the command line

function options(args) {
  const o = { _: [] };
  for (let i = 0; i < args.length; i++) {
    if (args[i].startsWith('--')) {
      const key = args[i].slice(2);
      if (key === 'ref') {
        o.ref = [];
        while (i + 1 < args.length && !args[i + 1].startsWith('--')) o.ref.push(args[++i]);
      } else o[key] = args[++i];
    } else o._.push(args[i]);
  }
  return o;
}

export { profile };

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const [command, ...rest] = process.argv.slice(2);
  const o = options(rest);
  const load = (file) => profile(basename(file), readPackets(file, readFileSync(file)));
  if (command === 'capture') capture(o);
  else if (command === 'profile') files(o._).forEach((f) => printProfile(load(f)));
  else if (command === 'compare') printCompare(load(o.ours), files(o.ref).map(load));
  else if (command === 'dump') dump(o._[0], Number(o.from ?? 0), Number(o.packets ?? 20));
  else {
    console.error('usage: node compare4607.mjs capture|profile|compare|dump …  (see the head of this file)');
    process.exitCode = 2;
  }
}
