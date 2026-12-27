// fmv's decoding measurement (M12 F4; README "Decoding several streams at once"), Windows only: plays one emcc
// stream N times at once in Chrome, Edge and Firefox, as fmv's video window plays it (mpegts.js, its settings), and
// records the frames decoded, shown and dropped, the browser's CPU and memory, emcc's and the machine's load.
// It serves decoding.html and the repository's mpegts.js on 127.0.0.1 to 127.0.0.4, port 18200, and passes /api to
// emcc (EMCC, default http://127.0.0.1:18106, login mode none); each browser gets a fresh profile in the temp folder,
// and only the processes on that profile are measured and closed. Run it in a desktop session with a display: a
// browser in a disconnected session counts its page as hidden and does not start the videos.
// Usage: node decoding.mjs <stream name> <browsers, e.g. chrome,edge,firefox> <counts, e.g. 4,9,16> [warm s] [seconds] [tag]
// Results: one JSON line per browser and count in decoding-<tag>.jsonl in the current folder.
import { createServer, request } from 'node:http';
import { execFileSync, spawn } from 'node:child_process';
import { appendFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const here = import.meta.dirname;
const [stream, browserList, countList, warmArg, secondsArg, tag] = process.argv.slice(2);
const warm = Number(warmArg ?? 10), seconds = Number(secondsArg ?? 60), runTag = tag ?? 'run';
const MPEGTS = join(here, '..', '..', '..', 'node_modules', 'mpegts.js', 'dist', 'mpegts.js');
const emcc = new URL(process.env.EMCC ?? 'http://127.0.0.1:18106');
const out = join(process.cwd(), `decoding-${runTag}.jsonl`);
const W = 1728, H = 1040;
const EXE = {
  chrome: process.env.CHROME ?? 'C:/Program Files/Google/Chrome/Application/chrome.exe',
  edge: process.env.EDGE ?? 'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  firefox: process.env.FIREFOX ?? 'C:/Program Files/Mozilla Firefox/firefox.exe',
};

let waiter = null;
const handler = (req, res) => {
  if (req.method === 'OPTIONS') {
    res.writeHead(204, { 'Access-Control-Allow-Origin': '*', 'Access-Control-Allow-Methods': 'GET, POST', 'Access-Control-Allow-Headers': '*' });
    res.end();
    return;
  }
  if (req.url.startsWith('/api/')) {
    const up = request({ host: emcc.hostname, port: emcc.port, path: req.url, method: req.method, headers: { ...req.headers, host: emcc.host } }, (r) => {
      res.writeHead(r.statusCode, { ...r.headers, 'access-control-allow-origin': '*' }); // the players on the other loopback addresses
      r.pipe(res);
    });
    up.on('error', () => res.destroy());
    req.pipe(up);
    res.on('close', () => up.destroy());
    return;
  }
  if (req.method === 'POST') {
    let body = '';
    req.on('data', (d) => (body += d)).on('end', () => {
      res.end('ok');
      const msg = JSON.parse(body);
      if (waiter) waiter(req.url, msg);
    });
    return;
  }
  const file = req.url.startsWith('/f4/mpegts.js') ? MPEGTS : join(here, 'decoding.html');
  res.writeHead(200, { 'Content-Type': file.endsWith('.js') ? 'text/javascript' : 'text/html', 'Cache-Control': 'no-store' });
  res.end(readFileSync(file));
};
// A browser keeps at most 6 HTTP/1.1 connections to one host and port, and each live stream holds one: the players
// are spread over 127.0.0.1 to 127.0.0.4 (at most 5 on each), each its own host for the browser.
const servers = [];
for (const host of ['127.0.0.1', '127.0.0.2', '127.0.0.3', '127.0.0.4']) {
  const sv = createServer(handler);
  await new Promise((r) => sv.listen(18200, host, r));
  servers.push(sv);
}
const server = { close: () => servers.forEach((sv) => sv.close()) };

const ps = (script) => JSON.parse(execFileSync('powershell.exe', ['-NoProfile', '-Command', script], { encoding: 'utf8', maxBuffer: 64 << 20 }));
function snapshot() {
  return ps(`$p = Get-CimInstance Win32_Process | Select-Object ProcessId,ParentProcessId,Name,KernelModeTime,UserModeTime,PrivatePageCount,WorkingSetSize,CommandLine;
$c = Get-CimInstance Win32_PerfRawData_PerfOS_Processor -Filter "Name='_Total'" | Select-Object PercentProcessorTime,Timestamp_Sys100NS;
@{ p = $p; c = $c } | ConvertTo-Json -Depth 3 -Compress`);
}
/** The browser's processes: those whose command line names the run's profile, and their children. */
function tree(snap, profile) {
  const ids = new Set(snap.p.filter((p) => p.CommandLine && p.CommandLine.includes(profile)).map((p) => p.ProcessId));
  let grew = true;
  while (grew) {
    grew = false;
    for (const p of snap.p) if (!ids.has(p.ProcessId) && ids.has(p.ParentProcessId)) { ids.add(p.ProcessId); grew = true; }
  }
  return snap.p.filter((p) => ids.has(p.ProcessId));
}
const cpu = (ps) => ps.reduce((n, p) => n + Number(p.KernelModeTime) + Number(p.UserModeTime), 0) / 1e7; // seconds
let javaPid = 0; // emcc's process, for its CPU beside the browser's
try {
  javaPid = Number(execFileSync('powershell.exe', ['-NoProfile', '-Command', `(Get-NetTCPConnection -LocalPort ${emcc.port || 80} -State Listen).OwningProcess`], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim());
} catch {
  console.log(`no server listens on ${emcc.host}`);
}
const cores = Number(execFileSync('powershell.exe', ['-NoProfile', '-Command', '(Get-CimInstance Win32_ComputerSystem).NumberOfLogicalProcessors'], { encoding: 'utf8' }).trim());

function next(kind, ms) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => { waiter = null; reject(new Error(`no ${kind} in ${ms} ms`)); }, ms);
    waiter = (url, msg) => { if (url === `/f4/${kind}`) { clearTimeout(timer); waiter = null; resolve(msg); } };
  });
}

function launch(browser, n, label) {
  const profile = join(tmpdir(), 'emcc-fmv-decoding', `${runTag}-${browser}-${n}`);
  mkdirSync(profile, { recursive: true });
  const url = `http://127.0.0.1:18200/f4/?n=${n}&stream=${stream}&label=${label}&warm=${warm}&seconds=${seconds}`;
  let args;
  if (browser === 'firefox') {
    writeFileSync(join(profile, 'user.js'), [
      'user_pref("browser.aboutwelcome.enabled", false);', 'user_pref("browser.shell.checkDefaultBrowser", false);',
      'user_pref("datareporting.policy.dataSubmissionPolicyBypassNotification", true);', 'user_pref("toolkit.telemetry.reportingpolicy.firstRun", false);',
      'user_pref("browser.startup.homepage_override.mstone", "ignore");', 'user_pref("trailhead.firstrun.didSeeAboutWelcome", true);',
    ].join('\n'));
    args = ['-profile', profile, '-no-remote', '-new-instance', '-width', String(W), '-height', String(H), url];
  } else {
    args = [`--user-data-dir=${profile}`, '--no-first-run', '--no-default-browser-check', '--disable-extensions', '--disable-sync',
      '--window-position=0,0', `--window-size=${W},${H}`, '--new-window', url];
  }
  spawn(EXE[browser], args, { detached: true, stdio: 'ignore' }).unref();
  return profile;
}

if (browserList === 'serve') {
  waiter = (url, msg) => console.log(url, JSON.stringify(msg).slice(0, 400));
  await new Promise((r) => setTimeout(r, seconds * 1000));
}
for (const browser of browserList === 'serve' ? [] : browserList.split(',')) {
  for (const n of countList.split(',').map(Number)) {
    const label = `${browser}-${n}`;
    console.log(`${label}: launching`);
    const profile = launch(browser, n, label);
    try {
      await next('mark', (warm + 60) * 1000);
      const s0 = snapshot();
      const peaks = { private: 0, working: 0 };
      const sampler = setInterval(() => {
        try {
          const t = tree(snapshot(), profile);
          peaks.private = Math.max(peaks.private, t.reduce((a, p) => a + Number(p.PrivatePageCount), 0));
          peaks.working = Math.max(peaks.working, t.reduce((a, p) => a + Number(p.WorkingSetSize), 0));
        } catch { /* a sample missed */ }
      }, 15000);
      const result = await next('result', (seconds + 60) * 1000);
      clearInterval(sampler);
      const s1 = snapshot();
      const t0 = tree(s0, profile), t1 = tree(s1, profile);
      const wall = (Number(s1.c.Timestamp_Sys100NS) - Number(s0.c.Timestamp_Sys100NS)) / 1e7;
      const idle = (s) => cpu(s.p.filter((p) => p.ProcessId === 0)); // the System Idle Process: idle time over all cores
      const busy = 1 - (idle(s1) - idle(s0)) / wall / cores;
      const browserCpu = (cpu(t1) - cpu(t0.filter((p) => t1.some((q) => q.ProcessId === p.ProcessId)))) / wall;
      const java = (cpu(s1.p.filter((p) => p.ProcessId === javaPid)) - cpu(s0.p.filter((p) => p.ProcessId === javaPid))) / wall;
      const inTree = new Set(t1.map((p) => p.ProcessId));
      const before = new Map(s0.p.map((p) => [p.ProcessId, Number(p.KernelModeTime) + Number(p.UserModeTime)]));
      const others = s1.p.filter((p) => p.ProcessId !== 0 && !inTree.has(p.ProcessId) && before.has(p.ProcessId))
        .map((p) => ({ name: `${p.Name}#${p.ProcessId}`, cores: (Number(p.KernelModeTime) + Number(p.UserModeTime) - before.get(p.ProcessId)) / 1e7 / wall }))
        .sort((x, y) => y.cores - x.cores).slice(0, 6).map((o) => `${o.name} ${o.cores.toFixed(2)}`);
      const priv = t1.reduce((a, p) => a + Number(p.PrivatePageCount), 0), work = t1.reduce((a, p) => a + Number(p.WorkingSetSize), 0);
      const row = { ...result, browser, processes: t1.length, browserCores: browserCpu, browserPercentOfMachine: (100 * browserCpu) / cores,
        javaCores: java, others, machineBusyPercent: 100 * busy, privateMB: Math.max(priv, peaks.private) / 1048576, workingSetMB: Math.max(work, peaks.working) / 1048576, cores };
      appendFileSync(out, JSON.stringify(row) + '\n');
      const shown = result.per.map((p) => p.shownPerSecond), dropped = result.per.reduce((a, p) => a + p.dropped, 0);
      console.log(`${label}: shown/s per video min ${Math.min(...shown).toFixed(1)} mean ${(shown.reduce((a, b) => a + b, 0) / shown.length).toFixed(1)}, dropped ${dropped}, browser ${browserCpu.toFixed(2)} cores (${row.browserPercentOfMachine.toFixed(0)} %), java ${java.toFixed(2)}, machine ${row.machineBusyPercent.toFixed(0)} %, private ${row.privateMB.toFixed(0)} MB, ${result.per[0].size}, window ${result.window}; others: ${others.join(', ')}`);
    } catch (e) {
      console.log(`${label}: FAILED ${e.message}`);
      appendFileSync(out, JSON.stringify({ label, browser, n, failed: e.message }) + '\n');
    }
    for (const p of tree(snapshot(), profile)) { // only this run's browser, by its profile
      try { execFileSync('taskkill', ['/PID', String(p.ProcessId), '/T', '/F'], { stdio: 'ignore' }); } catch { /* gone */ }
    }
    await new Promise((r) => setTimeout(r, 8000));
  }
}
server.close();
process.exit(0);
