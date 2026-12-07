// Quick run: @plugin-gmti @plugin-simulator @settings
// Quick run of this file alone: node tests/integration/run.mjs --skip-build -- specs/flows/port-change-gmti.spec.ts
import { readFileSync } from 'node:fs';
import { expect, test, type Locator, type Page, type TestInfo } from '@playwright/test';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { withM0, type LonLat } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';
import { freePort, pluginState, portState } from '../../lib/udp-ports';
import { direct } from '../../lib/geodesy.mjs';

// A port change on gmti's UDP links (MCA, 2026-12-01: a user reports that changing a simulator output's port fails, and
// that emcc seems to keep holding the old receiving port; most likely GMTI over UDP, the port changed while the sensor
// was running). In one emcc on loopback: the simulator's GMTI sensor on a running track sends through a gmti `out` link
// (`vista`, UDP) to port P1, and a gmti `in` link (`vista-in`) listens on P1 and makes the detections. Then the ports
// change, through Settings' API (PUT /api/settings/plugins/gmti, what the Settings page saves) or the Settings page:
//   1. while the sensor runs: both links, several times; only the in link's; only the out link's (and then the other);
//      once through the Settings page itself, the user's way;
//   2. before the first start;   3. stopped, changed, started again;   4. in first then out, and out first then in;
//   5. to P2 and back to P1;     6. the links switched off and on after the change.
// After each change: the old port (no emcc endpoint on it in the system's table, netstat; a new socket can bind it),
// the new one (held by emcc's in link), data passing again (new detections from the in link), the plugin's status line
// and its connection tasks (the Monitor's), and the server log (the run's log check: no error lines). No restart of emcc.
// Every result goes into the test's annotations as one line per step. Each test has a server of its own.

test.describe.configure({ timeout: 300_000 });

const SIMULATION = 'simulator.simulation';
const OUT = 'vista';
const IN = 'vista-in';
const PLATFORM: LonLat = [15.5, 58.5];
/** The ESA's FMV replay and TAK, WinTAK's and the owner's ports: never used. */
const AVOID = [8087, 8089, 18433, 14610, 14611, 14612, 14613];
/** How long data may take to pass again after a change: 2 revisits and a restart of the link's task. */
const PASS_MS = 20_000;

type Event = { entityType: string; entityId: string; operation: string; state: Record<string, any> | null };

async function json(server: OwnServer, method: string, path: string, body?: unknown): Promise<any> {
  const response = await fetch(`${server.baseUrl}${path}`, {
    method, headers: body === undefined ? {} : { 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  expect(response.status, `${method} ${path}: ${text}`).toBe(200);
  return text === '' ? null : JSON.parse(text);
}

async function applied(client: LiveClient, request: { entityType: string; operation: string }): Promise<void> {
  expect(await client.change(request), `${request.entityType} ${request.operation}`).toMatchObject({ outcome: 'applied' });
}

type Ports = { out: number; in: number; enabled?: boolean; inEnabled?: boolean; outEnabled?: boolean };

/** gmti's two links as Settings saves them (its other settings as they are). */
async function setLinks(server: OwnServer, p: Ports): Promise<void> {
  const url = '/api/settings/plugins/gmti';
  const { values } = await json(server, 'GET', url);
  await json(server, 'PUT', url, {
    ...values,
    links: [
      { name: OUT, mode: 'udp', direction: 'out', host: '127.0.0.1', port: p.out, enabled: p.outEnabled ?? p.enabled ?? true },
      { name: IN, mode: 'udp', direction: 'in', listen: { port: p.in }, enabled: p.inEnabled ?? p.enabled ?? true },
    ],
  });
}

type Rig = {
  server: OwnServer;
  live: LiveClient;
  testInfo: TestInfo;
  /** Detections the in link made so far. */
  detections: () => number;
  start: () => Promise<void>;
  pause: () => Promise<void>;
};

/** A Simulation layer, a runner far away (the sensors look only while a route runs), a platform with a GMTI sensor on the out link, and a target in reach. */
async function rig(server: OwnServer, testInfo: TestInfo, first: Ports): Promise<Rig> {
  await setLinks(server, first);
  const live = await LiveClient.open(server.baseUrl);
  await live.subscribe({ workspaces: ['*'] });
  const layer = createLayer('ITA port change', { workspace: SIMULATION, drawOrder: 1 });
  await applied(live, layer);
  const track = (name: string, at: LonLat) => {
    const t = createSymbol(layer.entityId, 0, { name }) as any;
    t.data.geometry.coordinates = at;
    t.data.symbol = { standard: 'APP-6B', sidc: 'SFGPUCI--------' };
    return t;
  };
  const route = createSymbol(layer.entityId, 0, { name: 'Runner route' }) as any;
  const coordinates: LonLat[] = [[-5.0, 40.0], [-5.6, 40.1]];
  route.data = {
    type: 'core.shape', dataType: 'simulator.route', dataSource: 'manual', layerId: layer.entityId,
    geometry: { type: 'LineString', coordinates },
    style: { strokeColor: '#2C784C', strokeWidth: 2, strokeDash: 'dash', pointMarkers: 'circle' },
    properties: { name: 'Runner route' }, label: route.data.label,
    extensions: { simulator: { points: coordinates.map(() => ({ speedKind: 'instant', speed: 30 / 3.6, events: [] })), groups: [], end: 'stop' } },
  };
  await applied(live, route);
  const runner = track('Runner', coordinates[0]);
  await applied(live, runner);
  await json(server, 'POST', '/api/plugins/simulator/put-on-route', { route: route.entityId, kind: 'single', objects: [runner.entityId] });
  const platform = track('Hawk 1', PLATFORM);
  await applied(live, platform);
  const [east] = direct([{ from: PLATFORM, azimuth: 90, metres: 60_000 }]) as LonLat[];
  await applied(live, track('East', east));
  await expect.poll(async () => ((await json(server, 'GET', '/api/plugins/simulator/sensors')).channels as Array<{ id: string }>).map((c) => c.id), { message: 'gmti\'s out link offered to the sensors' }).toContain(`gmti/${OUT}`);
  await json(server, 'POST', '/api/plugins/simulator/sensors', { platform: platform.entityId, create: true, revisitSeconds: 2, detectAll: true, mission: 'ITA PORTS', outputs: [`gmti/${OUT}`] });
  return {
    server, live, testInfo,
    detections: () => (live.events as Event[]).filter((e) => e.operation === 'create' && e.state?.dataType === 'gmti.detection' && e.state?.dataSource === IN).length,
    start: async () => { await json(server, 'POST', '/api/plugins/simulator/routes/start', {}); },
    pause: async () => { await json(server, 'POST', '/api/plugins/simulator/routes/pause', {}); },
  };
}

type Expect = {
  /** The port the in link should listen on now, held by emcc. */
  held: number;
  /** Ports emcc should no longer hold (and a new socket can bind). */
  released: number[];
  /** Whether new detections should come through now. */
  passes: boolean;
};

/** Checks the state after a change, records it as one annotation line, and asserts it softly (so every step is reported). */
async function check(r: Rig, step: string, want: Expect): Promise<void> {
  const t0 = Date.now();
  const before = r.detections();
  let passed = false;
  if (want.passes) {
    passed = await expect.poll(() => r.detections(), { timeout: PASS_MS }).toBeGreaterThanOrEqual(before + 2).then(() => true, () => false);
  } else {
    await new Promise((resolve) => setTimeout(resolve, 6_000)); // three revisits: none may come
    passed = r.detections() > before;
  }
  const took = Date.now() - t0;
  const held = await portState(r.server, want.held);
  const released = await Promise.all(want.released.map((p) => portState(r.server, p)));
  const plugin = await pluginState(r.server, 'gmti');
  const tasks = plugin.tasks.filter((t) => t.name === IN || t.name === OUT).map((t) => `${t.name} ${t.state}${t.reason ? ` (${t.reason})` : ''}`).join(', ');
  const line = [
    `data ${passed ? `passes (${(took / 1000).toFixed(1)} s)` : 'does not pass'}${want.passes ? '' : ' (none expected)'}`,
    `${want.held} held by emcc: ${held.emcc.join(' ') || 'no'}`,
    ...released.map((p) => `${p.port} released: ${p.emcc.length === 0 ? 'yes' : `no (${p.emcc.join(' ')})`}, bindable ${p.bindable ? 'yes' : `no (${p.bindError})`}`),
    `status ${plugin.state}: ${plugin.detail}`,
    `tasks: ${tasks}`,
  ].join('; ');
  r.testInfo.annotations.push({ type: step, description: line });
  console.log(`${step}: ${line}`);
  expect.soft(passed, `${step}: data ${want.passes ? 'passes' : 'does not pass'}`).toBe(want.passes);
  expect.soft(held.emcc, `${step}: emcc's in link holds ${want.held}`).toContain(`127.0.0.1:${want.held}`);
  for (const p of released) {
    expect.soft(p.emcc, `${step}: emcc no longer holds ${p.port}`).toEqual([]);
    expect.soft(p.bindable, `${step}: ${p.port} can be bound again (${p.bindError})`).toBe(true);
  }
  expect.soft(plugin.state, `${step}: gmti's state`).toBe('OK');
}

/** Two fresh ports, P1 and P2. */
async function twoPorts(): Promise<[number, number]> {
  const p1 = await freePort(AVOID);
  let p2 = await freePort(AVOID);
  while (p2 === p1) p2 = await freePort(AVOID);
  return [p1, p2];
}

test('scenario 1, the user\'s case: both ports changed while the sensor runs, five times over (P1, P2, P3, ...): each time the old port is released, the new one is held by the in link, and the detections come again, without a restart', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server }) => {
    let port = await freePort(AVOID);
    const r = await rig(server, testInfo, { out: port, in: port });
    try {
      await r.start();
      await check(r, '1 start on P1', { held: port, released: [], passes: true });
      for (let round = 1; round <= 5; round++) {
        const next = await freePort([...AVOID, port]);
        await setLinks(server, { out: next, in: next });
        await check(r, `1 round ${round}: both ${port} -> ${next}`, { held: next, released: [port], passes: true });
        port = next;
      }
    } finally {
      await r.live.close();
    }
  });
});

test('scenario 1 and 4 while running: only the in link\'s port changed (nothing passes, the old port released), then the out link\'s too; then only the out link\'s, then the in link\'s; three times each way', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server }) => {
    let port = await freePort(AVOID);
    const r = await rig(server, testInfo, { out: port, in: port });
    try {
      await r.start();
      await check(r, '4 start', { held: port, released: [], passes: true });
      for (let round = 1; round <= 3; round++) {
        const next = await freePort([...AVOID, port]);
        await setLinks(server, { out: port, in: next });
        await check(r, `4 in first, round ${round}: in ${port} -> ${next}`, { held: next, released: [port], passes: false });
        await setLinks(server, { out: next, in: next });
        await check(r, `4 in first, round ${round}: then out -> ${next}`, { held: next, released: [port], passes: true });
        port = next;
      }
      for (let round = 1; round <= 3; round++) {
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
  });
});

test('scenario 2: the ports changed before the first start; scenario 3: stopped, changed, started again', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server }) => {
    const [p1, p2] = await twoPorts();
    const r = await rig(server, testInfo, { out: p1, in: p1 });
    try {
      await new Promise((resolve) => setTimeout(resolve, 2_000)); // the links up on P1, nothing sent yet
      await setLinks(server, { out: p2, in: p2 });
      await r.start();
      await check(r, '2 changed before the first start', { held: p2, released: [p1], passes: true });

      const p3 = await freePort([...AVOID, p1, p2]);
      await r.pause();
      await setLinks(server, { out: p3, in: p3 });
      await new Promise((resolve) => setTimeout(resolve, 2_000));
      await r.start();
      await check(r, '3 paused, changed, started', { held: p3, released: [p1, p2], passes: true });
    } finally {
      await r.live.close();
    }
  });
});

test('scenario 5: to P2 and back to P1, three times, while running: P1 usable again each time', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server }) => {
    const [p1, p2] = await twoPorts();
    const r = await rig(server, testInfo, { out: p1, in: p1 });
    try {
      await r.start();
      await check(r, '5 start on P1', { held: p1, released: [], passes: true });
      for (let round = 1; round <= 3; round++) {
        await setLinks(server, { out: p2, in: p2 });
        await check(r, `5 round ${round}: to P2`, { held: p2, released: [p1], passes: true });
        await setLinks(server, { out: p1, in: p1 });
        await check(r, `5 round ${round}: back to P1`, { held: p1, released: [p2], passes: true });
      }
    } finally {
      await r.live.close();
    }
  });
});

test('scenario 6: after a change, the links switched off (both ports released) and on again; the in link alone off and on; and the change made while the links are off', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server }) => {
    const [p1, p2] = await twoPorts();
    const r = await rig(server, testInfo, { out: p1, in: p1 });
    try {
      await r.start();
      await check(r, '6 start on P1', { held: p1, released: [], passes: true });
      await setLinks(server, { out: p2, in: p2 });
      await check(r, '6 changed to P2', { held: p2, released: [p1], passes: true });
      await setLinks(server, { out: p2, in: p2, enabled: false });
      await new Promise((resolve) => setTimeout(resolve, 2_000));
      const off = await Promise.all([p1, p2].map((p) => portState(server, p)));
      testInfo.annotations.push({ type: '6 both off', description: off.map((p) => `${p.port}: emcc ${p.emcc.join(' ') || 'none'}, bindable ${p.bindable}`).join('; ') });
      for (const p of off) expect.soft(p.emcc, `6 both off: ${p.port} released`).toEqual([]);
      await setLinks(server, { out: p2, in: p2 });
      await check(r, '6 both on again', { held: p2, released: [p1], passes: true });
      await setLinks(server, { out: p2, in: p2, inEnabled: false });
      await new Promise((resolve) => setTimeout(resolve, 2_000));
      await setLinks(server, { out: p2, in: p2 });
      await check(r, '6 the in link off and on', { held: p2, released: [p1], passes: true });
      // Changed while off, then on: P1 again.
      await setLinks(server, { out: p2, in: p2, enabled: false });
      await setLinks(server, { out: p1, in: p1, enabled: false });
      await setLinks(server, { out: p1, in: p1 });
      await check(r, '6 changed to P1 while off, then on', { held: p1, released: [p2], passes: true });
    } finally {
      await r.live.close();
    }
  });
});

// ------------------------------------------------------------------- the Settings page, the user's way

function links(form: Locator): Locator {
  return form.getByRole('region', { name: 'Links', exact: true });
}

/** Settings › gmti, a saved link chosen, its folded groups opened. */
async function chooseLink(page: Page, name: string): Promise<Locator> {
  await page.goto('/#settings/plugin/gmti');
  const form = page.getByRole('tabpanel').last();
  await links(form).getByRole('button', { name, exact: true }).click();
  const side = links(form).getByRole('complementary');
  await expect(side.getByRole('button', { name: 'Save link', exact: true })).toBeVisible();
  const folded = side.locator('details:not([open]) > summary');
  for (let n = await folded.count(); n > 0; n = await folded.count()) await folded.first().click();
  return side;
}

/** A row of Settings › gmti's Links table as header → cell text, found by the link's name. */
async function tableRow(page: Page, name: string): Promise<Record<string, string>> {
  await page.goto('/#settings/plugin/gmti');
  const table = links(page.getByRole('tabpanel').last()).getByRole('table');
  await expect(table.getByRole('button', { name, exact: true })).toBeVisible();
  return table.evaluate((t, n) => {
    const text = (c: Element) => (c.textContent ?? '').trim();
    const heads = [...t.querySelectorAll('thead th')].map(text);
    const row = [...t.querySelectorAll('tbody tr')].find((r) => [...r.querySelectorAll('td, th')].some((c) => text(c) === n));
    const cells = row ? [...row.querySelectorAll('td, th')].map(text) : [];
    return Object.fromEntries(heads.map((h, i) => [h, cells[i] ?? '']));
  }, name);
}

async function save(side: Locator): Promise<void> {
  await side.getByRole('button', { name: 'Save link', exact: true }).click();
  await expect(side.getByRole('button', { name: 'Save link', exact: true }), 'saved').toBeDisabled();
}

test('scenario 1 through the Settings page while the sensor runs: the in link\'s "Listen on" port and the out link\'s port changed and saved; the trap of M10 gone (CR-0060): the in link shows one "Port", in "Listen on", and the table its listen port; a stored unused Port is named in the status, warned of once and cleared as the warning says', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, open }) => {
    const [p1, p2] = await twoPorts();
    const r = await rig(server, testInfo, { out: p1, in: p1 });
    try {
      await r.start();
      await check(r, 'UI start on P1', { held: p1, released: [], passes: true });
      const page = await open();

      // The right fields: the in link's Listen on › Port, then the out link's Port.
      let side = await chooseLink(page, IN);
      const listen = side.getByRole('group', { name: 'Listen on', exact: true });
      await listen.getByRole('textbox', { name: 'Port', exact: true }).fill(String(p2));
      await save(side);
      side = await chooseLink(page, OUT);
      await side.getByRole('textbox', { name: 'Port', exact: true }).first().fill(String(p2));
      await save(side);
      await check(r, 'UI both changed to P2 (Listen on › Port, then the out link\'s Port)', { held: p2, released: [p1], passes: true });

      // The trap of M10 (the ITA's report of 2026-12-01), fixed by CR-0060: a udp in link showed the peer's "Port", which
      // it does not use, above "Listen on › Port", and the Links table showed that one. Now the in link's form shows one
      // "Port", inside "Listen on", and no Host; the table shows the port it listens on.
      side = await chooseLink(page, IN);
      await expect(side.getByRole('textbox', { name: 'Port', exact: true }), 'a udp in link shows one "Port"').toHaveCount(1);
      await expect(listen.getByRole('textbox', { name: 'Port', exact: true }), 'it is "Listen on › Port"').toHaveValue(String(p2));
      await expect(side.getByRole('textbox', { name: 'Host', exact: true }), 'and no Host').toHaveCount(0);
      expect(await tableRow(page, IN), 'the table: the port the in link listens on').toMatchObject({ Host: '–', Port: String(p2) });

      // A link stored with the unused port (from before M10, or written to the API): kept until M11 (ALR A), the status
      // names it, the state stays OK, the log warns once, and the in link still listens on its own port.
      const p3 = await freePort([...AVOID, p1, p2]);
      const url = '/api/settings/plugins/gmti';
      const { values } = await json(server, 'GET', url);
      await json(server, 'PUT', url, { ...values, links: values.links.map((l: any) => (l.name === IN ? { ...l, port: p3 } : l)) });
      const note = `${IN} [in udp on 127.0.0.1:${p2}, Port ${p3} is not used]`;
      await expect.poll(async () => (await pluginState(server, 'gmti')).detail, { message: 'the status names the unused port' }).toContain(note);
      await check(r, 'API the in link stored with an unused Port P3', { held: p2, released: [p1, p3], passes: true });
      expect(await tableRow(page, IN), 'the table still shows the listen port').toMatchObject({ Host: '–', Port: String(p2) });
      const warning = new RegExp(`WARN .*${IN}: its Port ${p3} is not used`);
      const warnings = () => readFileSync(server.logFile, 'utf8').split(/\r?\n/).filter((l) => warning.test(l));
      expect(warnings(), 'the log warns once').toHaveLength(1);
      testInfo.annotations.push({ type: 'the warning', description: warnings()[0] });

      // Cleared as the warning says: Direction out, clear Port, Direction in, save. The note goes, the link stays on P2.
      side = await chooseLink(page, IN);
      await side.getByRole('combobox', { name: 'Direction', exact: true }).selectOption('out');
      const peerPort = side.getByRole('textbox', { name: 'Port', exact: true }).first();
      await expect(peerPort, 'out shows the stored Port').toHaveValue(String(p3));
      await peerPort.fill('');
      await side.getByRole('combobox', { name: 'Direction', exact: true }).selectOption('in');
      await save(side);
      const stored = (await json(server, 'GET', url)).values.links.find((l: any) => l.name === IN);
      testInfo.annotations.push({ type: 'UI the unused Port cleared', description: JSON.stringify(stored) });
      expect(stored.port, 'no Port stored').toBeUndefined();
      await expect.poll(async () => (await pluginState(server, 'gmti')).detail, { message: 'the note is gone' }).not.toContain('is not used');
      await check(r, 'UI the unused Port cleared', { held: p2, released: [p1, p3], passes: true });
      expect(warnings(), 'still one warning').toHaveLength(1);
    } finally {
      await r.live.close();
    }
  });
});
