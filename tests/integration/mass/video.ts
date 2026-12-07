// The mass test's phase 4, video (mass/PLAN.md section 5; M10 T5, owner AER B): a uav-simulation camera on a simulator
// track in A (and in every instance with --both) sends through its fmv out link to the next instance's fmv in link,
// through a tap of the test's (lib/uav.ts, as specs/external/uav-end-to-end does). The cameras see fmv's WMS imagery from
// the ESA's GeoServer when its status.mjs says it runs (else nothing is fetched and the run says so), and the ESA's
// Sundsvall DTED when it is there (else flat ground). The checks: at the tap, whole 188-byte packets, no continuity gap,
// every ST 0601 checksum right and no stall over 1 s for --duration; at the receiver, GET /streams lists the stream as
// H.264 and playable, and its FMV window plays without a player error (in an installed Edge or Chrome).
import { execFileSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { expect, type Browser } from '@playwright/test';
import { externalPath } from '../lib/external.mjs';
import { openApp } from '../lib/m0';
import type { OwnServer } from '../lib/own-server';
import { root } from '../lib/server.mjs';
import { flyCamera, installedBrowser, startTap, type Tap } from '../lib/uav';
import { freeUdp, getJson, postJson, putSettings, type Instance } from './instances';
import type { Report } from './report';

/**
 * The ESA's GeoServer (external/geoserver/README.md): WMS on loopback 8280, the group with OpenStreetMap's detail for
 * Stockholm, Göteborg and Malmö, in EPSG:4326 (GeoServer does not offer fmv's default EPSG:3006). Natural Earth alone
 * draws one colour a tile at fmv's 1 m a pixel, which fmv counts as "no imagery" (the first run, 2026-11-25).
 */
export const GEOSERVER_WMS = {
  url: 'http://127.0.0.1:8280/geoserver/wms',
  layer: 'emc2:sweden-detail',
  crs: 'EPSG:4326',
  format: 'image/png',
  source: 'The ESA\'s GeoServer: Natural Earth 1:10m and OpenStreetMap (Geofabrik, 2026-10-30)',
  licence: 'Natural Earth: public domain; OpenStreetMap: ODbL 1.0, © OpenStreetMap contributors',
};

/** The ESA's GeoServer status (external/geoserver/status.mjs): healthy or not, and its status line. */
export function geoserverStatus(): { healthy: boolean; line: string } {
  let text = '';
  try {
    text = execFileSync(process.execPath, [join(root, 'external', 'geoserver', 'status.mjs')], { encoding: 'utf8', timeout: 60_000, stdio: ['ignore', 'pipe', 'pipe'] });
  } catch (error: any) {
    text = String(error.stdout ?? '') + String(error.stderr ?? '');
  }
  const line = text.trim().split(/\r?\n/).filter((l) => /STATUS/.test(l)).pop() ?? text.trim().split(/\r?\n/).pop() ?? '';
  return { healthy: /STATUS:\s*healthy/i.test(line), line };
}

/** What phase 4 needs before the instances start: an encoder (the tree's servers get it as an argument). */
export function videoPrerequisite(release: string): { missing: string | null; serverArgs: string[] } {
  if (release !== '') return { missing: null, serverArgs: [] }; // the release ships its ffmpeg
  const ffmpeg = process.env.EMC2_FMV_FFMPEG;
  if (ffmpeg === undefined || !existsSync(ffmpeg)) return { missing: `phase 4: set EMC2_FMV_FFMPEG to an ffmpeg with h264_mf (the MCA's build in tools/ffmpeg); now ${ffmpeg ?? 'unset'}`, serverArgs: [] };
  return { missing: null, serverArgs: [`--emc2.conversions.ffmpeg=${ffmpeg}`] };
}

const lower = (i: number) => String.fromCharCode(97 + i);

type Pair = { sender: Instance; receiver: Instance; inName: string; tapPort: number; tap: Tap; cameraId?: string };

/** Phase 4. Adds its findings to `report.phase4` and `report.problems`. */
export async function phase4(instances: Instance[], report: Report, options: { both: boolean; duration: number; out: string }): Promise<void> {
  const phase = report.phase4;
  const wms = geoserverStatus();
  phase.wms = wms.healthy ? `${GEOSERVER_WMS.url} ${GEOSERVER_WMS.layer} (${GEOSERVER_WMS.crs}, ${GEOSERVER_WMS.format})` : 'not used';
  if (!wms.healthy) report.skippedParts.push(`phase 4, the WMS imagery: the ESA's GeoServer does not run (external/geoserver/status.mjs: "${wms.line}"); the cameras see no imagery`);
  const dted = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
  const terrain = dted !== '' && existsSync(join(dted, 'e017', 'n62.dt2')) ? dted : null;
  phase.terrain = terrain === null ? 'flat (no DTED)' : 'flat: the DTED is set, but Stockholm is outside its Sundsvall cells';

  // Who sends to whom: A to B, or with --both every instance to the next.
  const senders = options.both ? instances : instances.slice(0, 1);
  const inPorts = new Map<number, number>();
  for (const x of instances) inPorts.set(x.index, await freeUdp());
  const pairs: Pair[] = [];
  for (const s of senders) {
    const receiver = instances[(s.index + 1) % instances.length];
    const tapPort = await freeUdp();
    pairs.push({ sender: s, receiver, inName: `mass-video-from-${lower(s.index)}`, tapPort, tap: await startTap(tapPort, inPorts.get(receiver.index)!) });
  }
  try {
    for (const x of instances) {
      const links: any[] = [];
      const out = pairs.find((p) => p.sender === x);
      if (out) links.push({ name: `mass-video-to-${lower(out.receiver.index)}`, direction: 'out', mode: 'udp', address: '127.0.0.1', port: out.tapPort });
      const incoming = pairs.find((p) => p.receiver === x);
      if (incoming) links.push({ name: incoming.inName, direction: 'in', mode: 'udp', port: inPorts.get(x.index) });
      if (links.length === 0) continue;
      await putSettings(x.baseUrl, 'fmv', {
        links,
        ...(terrain === null ? {} : { terrainFolder: terrain }),
        ...(wms.healthy ? { wms: { enabled: true, tilePixels: 256, metresPerPixel: 1, token: '', ...GEOSERVER_WMS } } : {}),
      });
    }

    // The cameras, east over Stockholm (GeoServer's OpenStreetMap area) at 750 m, each on its own line.
    for (const p of pairs) {
      const values = (await getJson(`${p.sender.baseUrl}/api/settings/plugins/fmv`)).values;
      const outLink = (values.links as any[]).find((l) => l.direction === 'out');
      const latitude = 59.31 + 0.02 * p.sender.index;
      const { cameraId } = await flyCamera({ baseUrl: p.sender.baseUrl } as OwnServer, p.sender.live, outLink.id, {
        route: [[17.88, latitude], [18.12, latitude]], speed: 60, altitude: 750, azimuth: 90, depression: 30, fov: 20, mission: `Mass ${p.sender.name}`,
      });
      p.cameraId = cameraId;
    }
    for (const p of pairs) {
      await expect.poll(() => p.tap.sets.length, { timeout: 60_000, message: `phase 4, ${p.sender.name} → ${p.receiver.name}: ST 0601 at the tap (${p.tap.datagrams} datagrams)` }).toBeGreaterThan(25);
    }

    // --duration: the taps watched for stalls, and each receiver's window played meanwhile.
    const from = Date.now();
    const stalls = new Map<Pair, number[]>(pairs.map((p) => [p, []]));
    const stalled = new Set<Pair>();
    const watching = Promise.all(pairs.map((p) => play(p, Math.min(60_000, options.duration * 1000 - 5_000), options.out)));
    while (Date.now() - from < options.duration * 1000) {
      for (const p of pairs) {
        const quiet = Date.now() - p.tap.lastAt;
        if (quiet > 1_000 && !stalled.has(p)) {
          stalled.add(p);
          stalls.get(p)!.push(Date.now() - from);
        } else if (quiet <= 1_000) stalled.delete(p);
      }
      await new Promise((r) => setTimeout(r, 200));
    }
    const played = await watching;

    for (const [k, p] of pairs.entries()) {
      const what = `phase 4, ${p.sender.name} → ${p.receiver.name}`;
      const streams = (await getJson(`${p.receiver.baseUrl}/api/plugins/fmv/streams`)) as any[];
      const stream = streams.find((s) => s.name === p.inName);
      const fmv = ((await getJson(`${p.sender.baseUrl}/api/monitor`)).plugins as any[]).find((x) => x.id === 'fmv');
      const status = String(fmv?.compute?.tasks?.find((t: any) => /^render-/.test(t.name))?.details?.status ?? fmv?.detail ?? '');
      const count = (name: string) => Number(new RegExp(`${name} (\\d+)`).exec(status)?.[1] ?? 0);
      const checksumFaults = p.tap.sets.filter((s) => !s.checksumOk).length;
      phase[what] = {
        datagrams: p.tap.datagrams,
        badDatagrams: p.tap.badDatagrams.length,
        continuityGaps: p.tap.continuityGaps,
        st0601Sets: p.tap.sets.length,
        checksumFaults,
        stallsAtS: stalls.get(p)!.map((ms) => Math.round(ms / 1000)),
        stream: stream === undefined ? 'not listed' : { format: stream.format, playable: stream.playable, width: stream.width, height: stream.height },
        played: played[k],
        wms: { fetched: count('wms fetched'), fromCache: count('wms from cache'), failed: count('wms failed') },
        noImagery: count('no imagery'),
        imageryFailed: count('imagery failed'),
        late: count('late'),
        sender: status,
      };
      if (p.tap.datagrams === 0) report.problems.push(`${what}: no datagrams at the tap`);
      if (p.tap.badDatagrams.length > 0) report.problems.push(`${what}: ${p.tap.badDatagrams.length} datagrams not 7 x 188 bytes of packets (${p.tap.badDatagrams.slice(0, 3).join('; ')})`);
      if (p.tap.continuityGaps > 0) report.problems.push(`${what}: ${p.tap.continuityGaps} continuity gaps`);
      if (checksumFaults > 0) report.problems.push(`${what}: ${checksumFaults} ST 0601 checksum faults`);
      if (stalls.get(p)!.length > 0) report.problems.push(`${what}: ${stalls.get(p)!.length} stalls over 1 s (at ${stalls.get(p)!.map((ms) => Math.round(ms / 1000)).join(', ')} s)`);
      if (stream === undefined) report.problems.push(`${what}: ${p.receiver.name}'s GET /streams does not list ${p.inName}`);
      else if (stream.format !== 'H.264' || stream.playable !== true) report.problems.push(`${what}: ${p.receiver.name}'s stream is ${stream.format}, playable ${stream.playable}`);
      if (typeof played[k] === 'object' && played[k] !== null) {
        const r = played[k] as { seconds: number; watchedS: number; errors: string[] };
        if (r.errors.length > 0) report.problems.push(`${what}: console errors or failed requests on ${p.receiver.name}'s page while the FMV window played: ${r.errors.slice(0, 3).join('; ')}`);
        if (r.seconds < r.watchedS * 0.9) report.problems.push(`${what}: the FMV window played ${r.seconds.toFixed(1)} s of ${r.watchedS} s`);
      } else if (typeof played[k] === 'string' && /^failed/.test(played[k] as string)) report.problems.push(`${what}: the FMV window: ${played[k]}`);
      if (wms.healthy && count('wms fetched') + count('wms from cache') === 0) report.problems.push(`${what}: no WMS tile fetched or taken from the cache (${status})`);
      if (wms.healthy && count('wms failed') > 0) report.problems.push(`${what}: ${count('wms failed')} WMS tiles failed`);
    }
    phase.durationS = Math.round((Date.now() - from) / 1000);
  } finally {
    for (const p of pairs) {
      if (p.cameraId !== undefined) await postJson(`${p.sender.baseUrl}/api/plugins/uav-simulation/cameras/${p.cameraId}/stop`, {}).catch(() => undefined);
      await p.tap.close();
    }
  }
}

let browser: Browser | null | undefined;

/** The receiver's FMV window on the pair's stream for `ms`: how far the video played and the player's errors. */
async function play(p: Pair, ms: number, out: string): Promise<{ seconds: number; watchedS: number; errors: string[] } | string> {
  if (browser === undefined) browser = await installedBrowser();
  if (browser === null) return 'not checked: neither an installed Edge nor Chrome';
  const context = await browser.newContext({ baseURL: p.receiver.baseUrl, serviceWorkers: 'block' });
  try {
    const page = await context.newPage();
    const errors: string[] = [];
    page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
    page.on('pageerror', (e) => errors.push(`uncaught ${e.message}`));
    // At the context, so a worker's requests count too (the first two runs had a 404 the page's own listener missed).
    context.on('response', (r) => { if (r.status() >= 400) errors.push(`${r.status()} ${r.request().method()} ${new URL(r.url()).pathname}`); });
    context.on('requestfailed', (r) => { if (!/ERR_ABORTED/.test(r.failure()?.errorText ?? '')) errors.push(`failed ${r.method()} ${new URL(r.url()).pathname}: ${r.failure()?.errorText}`); });
    await openApp(page);
    const panel = page.getByRole('region', { name: 'FMV', exact: true }).last();
    const row = panel.getByRole('listbox', { name: 'FMV streams' }).getByRole('option').filter({ hasText: p.inName });
    await expect(row).toHaveAccessibleName(/H\.264 · .*Live.*Watch$/, { timeout: 30_000 });
    await row.getByRole('button', { name: 'Watch' }).click();
    const video = page.locator('video.fmv-window-video');
    await expect.poll(() => video.evaluate((v: HTMLVideoElement) => v.videoWidth), { timeout: 15_000 }).toBeGreaterThan(0);
    const t0 = await video.evaluate((v: HTMLVideoElement) => v.currentTime);
    await page.waitForTimeout(ms);
    const t1 = await video.evaluate((v: HTMLVideoElement) => v.currentTime);
    await page.screenshot({ path: join(out, `phase4-${p.sender.name}-to-${p.receiver.name}.png`) });
    return { seconds: t1 - t0, watchedS: Math.round(ms / 1000), errors };
  } catch (error: any) {
    return `failed: ${String(error?.message ?? error).split(/\r?\n/)[0]}`;
  } finally {
    await context.close();
  }
}

/** Closes the browser phase 4 opened, if any. */
export async function closeVideoBrowser(): Promise<void> {
  if (browser) await browser.close();
  browser = undefined;
}
