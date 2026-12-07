// Quick run: @settings
// Quick run of this file alone (needs the ESA's OpenTelemetry Collector, external/otel-collector/README.md):
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'
//   node tests/integration/run.mjs --skip-build -- specs/external/otlp-export.spec.ts
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type Page } from '@playwright/test';
import { EXTERNAL_ROOT } from '../../lib/external.mjs';
import { createLayer, createSymbol } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import { root } from '../../lib/server.mjs';

// M10 T6, the OTLP export (C6; ADR-0013, server/docs/otlp-export.md) against the ESA's OpenTelemetry Collector (E1):
// a server of the test's own with emc2.telemetry.otlp.endpoint=http://127.0.0.1:4318 and the shortest interval, 5 s.
// The Monitor's numbers arrive as metrics, and nothing else: the collector takes a batch of metrics per send (its
// log, one line per batch) and its metrics file grows, while its traces and logs files stay as they were. The
// Monitor's OpenTelemetry tile says "Sending", then "Failing" once the collector is stopped, with the server's one
// warning, and "Sending" again with the server's one "works again" when it is back.
// The content (owner AJD A, read-only and only through the sheet's received.mjs): the run's exports, picked by
// service.name emcc and the run's time window, come from one sender, with the design note's resource (service.version
// the release's name, a UUID as service.instance.id), scope, gauges and cumulative monotonic sums, and values as the
// Monitor shows them (layers, objects, processors, basemap-osm running), uptime rising from export to export.
// The collector only through its sheet's start, stop, status, logs and received commands; its files are never
// cleared or changed. A collector that is already running is not this test's to stop: the test is then
// skipped, with the reason. EMC2_OTEL_COLLECTOR names another folder of the sheet's scripts (default
// external/otel-collector). About 1.5 minutes.

test.describe.configure({ timeout: 300_000 });

const SCRIPTS = process.env.EMC2_OTEL_COLLECTOR ?? join(root, 'external', 'otel-collector');
const ENDPOINT = 'http://127.0.0.1:4318';
const INTERVAL = 5;

type Received = Record<'metrics' | 'traces' | 'logs', { bytes: number; modified: string } | null>;
type Status = { running: boolean; accepting: boolean; healthy: boolean; received: Received };
type Telemetry = { state: string; endpoint: string | null; intervalSeconds: number; lastSentMillis: number | null; lastError: string | null; sent: number; failed: number; skipped: number };

function collector(command: string, ...args: string[]): { status: number | null; stdout: string; stderr: string } {
  const r = spawnSync(process.execPath, [join(SCRIPTS, `${command}.mjs`), ...args], { cwd: root, encoding: 'utf8', timeout: 60_000, maxBuffer: 256 * 1024 * 1024 });
  return { status: r.status, stdout: r.stdout ?? '', stderr: r.stderr ?? '' };
}

function status(): Status {
  return JSON.parse(collector('status', '--json').stdout) as Status;
}

/** The collector's batches since its start (its log is emptied at each start on Windows): one line per batch. */
function batches(): { metrics: number; other: string[] } {
  const lines = collector('logs', 'errors', '2000').stdout.split(/\r?\n/);
  return {
    metrics: lines.filter((l) => /\bMetrics\b.*"data points"/.test(l)).length,
    other: lines.filter((l) => /\b(Traces|Logs)\b.*"(spans|log records)"/.test(l)),
  };
}

type Attribute = { key: string; value: { stringValue?: string; intValue?: string; doubleValue?: number; boolValue?: boolean } };
type Point = { attributes?: Attribute[]; timeUnixNano: string; startTimeUnixNano?: string; asInt?: string; asDouble?: number };
type Metric = { name: string; unit?: string; gauge?: { dataPoints: Point[] }; sum?: { dataPoints: Point[]; aggregationTemporality: number; isMonotonic?: boolean } };
type ResourceMetrics = { resource: { attributes: Attribute[] }; scopeMetrics: Array<{ scope: { name: string }; metrics: Metric[] }> };

const attr = (list: Attribute[] | undefined, key: string) => {
  const v = (list ?? []).find((a) => a.key === key)?.value;
  return v === undefined ? undefined : (v.stringValue ?? v.intValue ?? v.doubleValue ?? v.boolValue);
};

/** emcc's exports in the collector's metrics file within [fromMs, toMs] among its last 100 lines, oldest first (received.mjs, read-only). */
function exportsOfRun(fromMs: number, toMs: number): ResourceMetrics[] {
  const r = collector('received', '--last', '100', 'metrics');
  expect(r.status, `received.mjs: ${r.stderr}`).toBe(0);
  const from = BigInt(fromMs) * 1_000_000n;
  const to = BigInt(toMs) * 1_000_000n;
  return r.stdout.split(/\r?\n/).filter(Boolean).flatMap((line) => (JSON.parse(line).resourceMetrics ?? []) as ResourceMetrics[])
    .filter((rm) => attr(rm.resource.attributes, 'service.name') === 'emcc')
    .filter((rm) => rm.scopeMetrics.some((sm) => sm.metrics.some((m) => (m.gauge ?? m.sum)!.dataPoints.some((p) => BigInt(p.timeUnixNano) >= from && BigInt(p.timeUnixNano) <= to))));
}

function metric(rm: ResourceMetrics, name: string): Metric | undefined {
  return rm.scopeMetrics.flatMap((sm) => sm.metrics).find((m) => m.name === name);
}

/** A metric's value: of its one data point, or of the point whose attributes include `where`. */
function value(rm: ResourceMetrics, name: string, where: Record<string, string> = {}): number | undefined {
  const m = metric(rm, name);
  const p = (m?.gauge ?? m?.sum)?.dataPoints.find((d) => Object.entries(where).every(([k, v]) => attr(d.attributes, k) === v));
  return p === undefined ? undefined : p.asDouble ?? Number(p.asInt);
}

async function telemetry(baseUrl: string): Promise<Telemetry> {
  return (await (await fetch(`${baseUrl}/api/monitor`)).json()).core.telemetry as Telemetry;
}

function tile(page: Page) {
  return page.getByRole('region', { name: 'Core' }).getByRole('group', { name: 'OpenTelemetry' });
}

test('T6: the Monitor\'s metrics reach the ESA\'s OpenTelemetry Collector over OTLP/HTTP JSON every 5 s, with no traces and no logs; with the collector stopped the OpenTelemetry tile says "Failing" and the server warns once, and it sends again once the collector is back', async ({ browser }, testInfo) => {
  test.skip(EXTERNAL_ROOT === '', 'set EMC2_EXTERNAL_ROOT to the ESA\'s external services folder');
  test.skip(!existsSync(join(SCRIPTS, 'start.mjs')), `the collector's scripts are not at ${SCRIPTS} (E1, on main)`);
  test.skip(status().running, 'the collector is already running: this test stops only a collector it started');

  const started = collector('start');
  expect(started.status, `the collector starts: ${started.stdout}${started.stderr}`).toBe(0);
  let running = true;
  try {
    const before = status();
    testInfo.annotations.push({ type: 'collector before', description: JSON.stringify(before) });
    expect(before.healthy, 'the collector is healthy (loopback 4318 only)').toBe(true);

    await withM0(testInfo, browser, async ({ server, live, open }) => {
      const runStart = Date.now();
      // Something in the store, so that its counts are not only the start's.
      const layer = createLayer('ITA OTLP', { drawOrder: 1 });
      expect(await live.change(layer)).toMatchObject({ outcome: 'applied' });
      expect(await live.change(createSymbol(layer.entityId, 11))).toMatchObject({ outcome: 'applied' });
      // Sending: two sends at least, each a batch of metrics at the collector.
      await expect.poll(async () => (await telemetry(server.baseUrl)).sent, { timeout: 30_000, message: 'two sends' }).toBeGreaterThanOrEqual(2);
      const ok = await telemetry(server.baseUrl);
      testInfo.annotations.push({ type: 'telemetry, sending', description: JSON.stringify(ok) });
      expect(ok).toMatchObject({ state: 'ok', endpoint: `${ENDPOINT}/v1/metrics`, intervalSeconds: INTERVAL, failed: 0, lastError: null });
      await expect.poll(() => batches().metrics, { timeout: 10_000, message: 'the collector took a batch of metrics per send' }).toBeGreaterThanOrEqual(ok.sent);
      const after = status();
      testInfo.annotations.push({ type: 'collector after sends', description: JSON.stringify(after) });
      expect(after.received.metrics?.bytes ?? 0, 'the metrics file grew').toBeGreaterThan(before.received.metrics?.bytes ?? 0);
      expect(after.received.traces, 'no traces').toEqual(before.received.traces);
      expect(after.received.logs, 'no logs').toEqual(before.received.logs);
      expect(batches().other, 'no batches of traces or logs').toEqual([]);

      // The content, against the design note (section 3) and the Monitor.
      const monitor = await (await fetch(`${server.baseUrl}/api/monitor`)).json();
      const health = await (await fetch(`${server.baseUrl}/api/health`)).json();
      await expect.poll(() => exportsOfRun(runStart, Date.now()).length, { timeout: 15_000, message: "the run's exports in received.mjs" }).toBeGreaterThanOrEqual(2);
      const exports = exportsOfRun(runStart, Date.now());
      const senders = [...new Set(exports.map((rm) => attr(rm.resource.attributes, 'service.instance.id')))];
      const newest = exports.at(-1)!;
      testInfo.annotations.push({ type: "the run's exports", description: JSON.stringify({ count: exports.length, senders, names: newest.scopeMetrics.flatMap((sm) => sm.metrics.map((m) => m.name)) }) });
      expect(senders, "one sender in the run's window").toHaveLength(1);
      expect(String(senders[0]), 'service.instance.id: a UUID').toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
      expect(attr(newest.resource.attributes, 'service.version'), "service.version: the release's name").toBe(health.version.name);
      expect(newest.scopeMetrics.map((sm) => sm.scope.name), 'the scope').toEqual(['dev.emcc.ecore']);
      for (const name of ['emcc.uptime', 'emcc.store.layers', 'emcc.store.objects', 'jvm.cpu.count', 'emcc.plugin.running', 'emcc.worker.queued']) {
        expect(metric(newest, name)?.gauge, `${name}: a gauge`).toBeDefined();
      }
      for (const name of ['emcc.worker.messages.processed', 'emcc.plugin.asks.refused']) {
        expect(metric(newest, name)?.sum, `${name}: a sum`).toMatchObject({ aggregationTemporality: 2, isMonotonic: true });
      }
      expect(value(newest, 'emcc.store.layers'), 'layers as the Monitor').toBe(monitor.core.layers);
      expect(value(newest, 'emcc.store.objects'), 'objects as the Monitor').toBe(monitor.core.objects);
      expect(monitor.core.objects, 'the symbol counted').toBeGreaterThanOrEqual(1);
      expect(value(newest, 'jvm.cpu.count'), 'processors as the Monitor').toBe(monitor.core.jvm.processors);
      expect(value(newest, 'emcc.plugin.running', { 'emcc.plugin.id': 'basemap-osm' }), 'basemap-osm running').toBe(1);
      const uptimes = exports.map((rm) => value(rm, 'emcc.uptime')!);
      expect(uptimes.every((u, i) => i === 0 || u > uptimes[i - 1]), `uptime rises: ${uptimes}`).toBe(true);
      expect(JSON.stringify(exports), 'no layer name in the export').not.toContain('ITA OTLP');

      const page = await open();
      await page.goto(`${server.baseUrl}/#monitor`);
      await expect(tile(page).locator('.monitor-tile-value')).toHaveText('Sending', { timeout: 20_000 });
      await expect(tile(page)).toContainText(`to ${ENDPOINT}/v1/metrics every ${INTERVAL} s`);

      // The collector stops: the next send fails, the tile says so, the server warns once.
      const stopped = collector('stop');
      expect(stopped.status, `the collector stops: ${stopped.stdout}${stopped.stderr}`).toBe(0);
      running = false;
      await expect.poll(async () => (await telemetry(server.baseUrl)).state, { timeout: 20_000, message: 'failing' }).toBe('failing');
      await expect(tile(page).locator('.monitor-tile-value'), 'the tile with no collector').toHaveText('Failing', { timeout: 20_000 });
      await expect(tile(page)).toContainText('not sending');
      // Two more intervals: still one warning, the failures counted.
      await expect.poll(async () => (await telemetry(server.baseUrl)).failed, { timeout: 20_000, message: 'failures counted' }).toBeGreaterThanOrEqual(2);
      const failing = await telemetry(server.baseUrl);
      testInfo.annotations.push({ type: 'telemetry, failing', description: JSON.stringify(failing) });
      expect(failing.lastError, 'why it failed').not.toBeNull();
      const warnings = () => readFileSync(server.logFile, 'utf8').split(/\r?\n/).filter((l) => /OTLP export to \S+ failed/.test(l));
      expect(warnings(), 'one warning while failing').toHaveLength(1);

      // Back: the next send works, the server says so once, the tile says "Sending".
      const restarted = collector('start');
      expect(restarted.status, `the collector starts again: ${restarted.stdout}${restarted.stderr}`).toBe(0);
      running = true;
      await expect.poll(async () => (await telemetry(server.baseUrl)).state, { timeout: 20_000, message: 'ok again' }).toBe('ok');
      await expect(tile(page).locator('.monitor-tile-value'), 'the tile again').toHaveText('Sending', { timeout: 20_000 });
      await expect.poll(() => batches().metrics, { timeout: 10_000, message: 'a batch after the restart' }).toBeGreaterThanOrEqual(1);
      const log = readFileSync(server.logFile, 'utf8');
      expect(log.split(/\r?\n/).filter((l) => /OTLP export to \S+ works again/.test(l)), 'one "works again"').toHaveLength(1);
      expect(warnings(), 'still one warning').toHaveLength(1);
      const last = status();
      expect(last.received.traces, 'still no traces').toEqual(before.received.traces);
      expect(last.received.logs, 'still no logs').toEqual(before.received.logs);
    }, { serverArgs: [`--emc2.telemetry.otlp.endpoint=${ENDPOINT}`, `--emc2.telemetry.otlp.interval=${INTERVAL}s`] });
  } finally {
    if (running) collector('stop');
  }
});
