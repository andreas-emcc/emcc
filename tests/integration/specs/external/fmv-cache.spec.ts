// Quick run: @plugin-fmv @plugin-uav-simulation @streams
// Quick run of this file alone (needs an ffmpeg with h264_mf and the ESA's Sundsvall DTED):
//   $env:EMC2_FMV_FFMPEG = '<an ffmpeg.exe>'; $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'
//   node tests/integration/run.mjs --skip-build -- specs/external/fmv-cache.spec.ts
import { existsSync, mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { LiveClient } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';
import { freeUdpPort } from '../../lib/udp-peer.mjs';
import { flyCamera, fmvSettings, json, states, type State, terrainGround } from '../../lib/uav';
import { pluginState } from '../../lib/udp-ports';
import { startWmsDouble } from '../../lib/wms-double.mjs';

// fmv's WMS tiles in its plugin cache (M11 T1; ECore's C8 and fmv's F3, CR-0062 part 1): a uav-simulation camera flies
// a simulator track east over Sundsvall, sending to an fmv output link (UDP to a port nobody reads) whose camera sees
// WMS tiles from the ITA's WMS double (grey cells, so not "no imagery", a few kB a tile; EPSG:3857, PNG, 256 px at 0.25 m per pixel: the smallest blocks, 4 × 4 tiles of
// 64 m), its imagery folder empty:
//   - past the documents' old bound: more than 950 blocks are kept (fmv's count and the Monitor's cache entries), with
//     no "storage is full" (until F3, fmv kept at most 950 block documents);
//   - a lower limit: wms.cacheMegabytes set to 10 makes ECore remove the least recent blocks at once down to 10 MiB,
//     the Monitor's line and fmv's count follow, and the flight goes on fetching and keeping within it.
//   - the drive's reserve: with the dev-only emc2.dev.cache-free-bytes just under 1 GiB (the CDA's test aid), every put
//     is refused: nothing is kept, the Monitor's line says its last put was refused at the reserve, and fmv says
//     "not keeping tiles (the drive is nearly full)" while it still fetches and shows the tiles.
// About 14 minutes.

test.describe.configure({ timeout: 1_500_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const OUT_LINK = 'ITA cache out';
const OLD_BOUND = 950;
/**
 * East over Sundsvall's coast, back 9 km further north and east again, within the DTED's cell (17° to 18° E), about
 * 150 km, latitude ≠ longitude: at 250 m/s about 10 minutes, so that well over 950 blocks of 256 m are seen (on
 * 2026-12-08, 947 after the first two legs).
 */
const ROUTE: [number, number][] = [[17.0, 62.40], [17.95, 62.40], [17.95, 62.48], [17.0, 62.48], [17.0, 62.56], [17.95, 62.56]];

type Cache = { entries: number; bytes: number; limit: number; driveReserve: boolean } | null;

async function monitorCache(server: OwnServer): Promise<Cache> {
  const monitor = await json(server, 'GET', '/api/monitor');
  return (monitor.plugins as State[]).find((p) => p.id === 'fmv')?.cache ?? null;
}

async function tiles(server: OwnServer): Promise<State> {
  return (await json(server, 'GET', '/api/plugins/fmv/wms/source')).tiles;
}

test('fmv\'s WMS tiles in its plugin cache (C8, F3; CR-0062): past the old bound of 950 block documents, more blocks are kept, with no "storage is full"; wms.cacheMegabytes lowered to 10 removes the least recent down to 10 MiB at once, and the Monitor\'s line and fmv\'s count follow', async ({ browser }, testInfo) => {
  test.skip(FFMPEG === undefined || !existsSync(FFMPEG), `set EMC2_FMV_FFMPEG to an ffmpeg with h264_mf (the MCA's build in tools/ffmpeg); now ${FFMPEG ?? 'unset'}`);
  test.skip(DTED === '' || !existsSync(join(DTED, 'e017', 'n62.dt2')), `${externalMissing('the Sundsvall DTED', DTED)} (the ESA's external/terrain; or set EMC2_TERRAIN_DTED)`);
  const wms = await startWmsDouble({ checker: true });
  try {
    await withM0(testInfo, browser, async ({ server }) => {
      const live = await LiveClient.open(server.baseUrl);
      await live.subscribe({ workspaces: ['*'] });
      try {
        // An empty imagery folder: every tile the camera sees comes from the WMS.
        const imagery = testInfo.outputPath('imagery');
        mkdirSync(imagery, { recursive: true });
        const outPort = await freeUdpPort();
        await terrainGround(server, DTED); // fmv's ground from terrain (M12 F2)
        const values = await fmvSettings(server, (v) => ({
          ...v,
          imageryFolder: imagery,
          wms: { ...v.wms, enabled: true, url: wms.url, layer: 'ita:land', crs: 'EPSG:3857', format: 'image/png', tilePixels: 256, metresPerPixel: 0.25, requestsAtOnce: 12, cacheMegabytes: 250 },
          links: [{ name: OUT_LINK, direction: 'out', mode: 'udp', address: '127.0.0.1', port: outPort }],
        }));
        const outLink = (values.links as State[]).find((l) => l.name === OUT_LINK)!;
        const first = await monitorCache(server);
        testInfo.annotations.push({ type: 'the Monitor\'s cache at the start', description: JSON.stringify(first) });
        expect(first, 'fmv\'s cache on the Monitor, its limit 250 MB').toMatchObject({ limit: 250 * 1024 * 1024, driveReserve: false });

        const { trackId, camera } = await flyCamera(server, live, outLink.id, { route: ROUTE, speed: 250, altitude: 750, azimuth: 90, depression: 30, fov: 20, mission: 'ITA cache' });
        // Every 30 s, a line of how it goes: the blocks kept, the GetMaps, the track's place, the camera's state.
        const watch = setInterval(() => {
          void (async () => {
            const at = states(live, trackId).at(-1)?.at ?? null;
            const c = await camera().catch(() => null);
            const m = await monitorCache(server).catch(() => null);
            console.log(`fmv-cache: ${m?.entries ?? '?'} blocks, ${m?.bytes ?? '?'} bytes, ${wms.getMaps().length} GetMap; track ${JSON.stringify(at)}; camera ${c?.state} ${c?.outputState ?? ''} ${c?.outputDetail ?? ''}`);
          })();
        }, 30_000);
        try {

        // Past the old bound.
        const started = Date.now();
        await expect.poll(async () => (await monitorCache(server))?.entries ?? 0, { timeout: 720_000, intervals: [5_000], message: `more than ${OLD_BOUND} blocks kept` }).toBeGreaterThan(OLD_BOUND);
        const past = await monitorCache(server);
        const counted = await tiles(server);
        const status = await pluginState(server, 'fmv');
        testInfo.annotations.push({ type: 'past the old bound', description: `${Math.round((Date.now() - started) / 1000)} s; Monitor ${JSON.stringify(past)}; fmv's tiles ${JSON.stringify(counted)}; GetMap ${wms.getMaps().length}` });
        expect(past!.bytes, 'within its limit').toBeLessThanOrEqual(past!.limit);
        expect(status.detail, 'no "storage is full"').not.toContain('storage is full');
        expect(counted.notKeeping ?? null, 'keeping tiles').toBeNull();

        // A lower limit: 10 MB.
        const bytesBefore = past!.bytes;
        await fmvSettings(server, (v) => ({ ...v, wms: { ...v.wms, cacheMegabytes: 10 } }));
        const limit = 10 * 1024 * 1024;
        await expect.poll(async () => (await monitorCache(server))?.limit, { timeout: 15_000, message: 'the limit on the Monitor' }).toBe(limit);
        const lowered = await monitorCache(server);
        testInfo.annotations.push({ type: 'lowered to 10 MB', description: `before ${bytesBefore} bytes; after ${JSON.stringify(lowered)}; fmv's tiles ${JSON.stringify(await tiles(server))}` });
        expect(lowered!.bytes, 'down to the limit at once').toBeLessThanOrEqual(limit);
        if (bytesBefore > limit) expect(lowered!.entries, 'the least recent removed').toBeLessThan(past!.entries);
        else testInfo.annotations.push({ type: 'note', description: `the ${past!.entries} blocks held only ${bytesBefore} bytes, under 10 MiB: nothing to remove` });

        // The flight goes on, kept within the lower limit.
        const getMapsThen = wms.getMaps().length;
        await expect.poll(() => wms.getMaps().length, { timeout: 60_000, message: 'still fetching' }).toBeGreaterThan(getMapsThen + 50);
        const later = await monitorCache(server);
        testInfo.annotations.push({ type: 'later', description: JSON.stringify(later) });
        expect(later!.bytes, 'still within 10 MiB').toBeLessThanOrEqual(limit);
        expect(later!.driveReserve, 'no drive reserve refusal').toBe(false);
        } finally {
          clearInterval(watch);
        }
      } finally {
        await live.close();
      }
    }, { serverArgs: [`--emc2.conversions.ffmpeg=${FFMPEG}`] });
  } finally {
    await wms.close();
  }
});

test('the plugin cache\'s drive reserve (C8, F3; CR-0062, owner APQ A): with less than 1 GiB free on the data folder\'s drive (emc2.dev.cache-free-bytes), every put of fmv\'s is refused; nothing is kept, the Monitor names the reserve, and fmv says it is not keeping tiles while it goes on fetching', async ({ browser }, testInfo) => {
  test.skip(FFMPEG === undefined || !existsSync(FFMPEG), `set EMC2_FMV_FFMPEG to an ffmpeg with h264_mf (the MCA's build in tools/ffmpeg); now ${FFMPEG ?? 'unset'}`);
  test.skip(DTED === '' || !existsSync(join(DTED, 'e017', 'n62.dt2')), `${externalMissing('the Sundsvall DTED', DTED)} (the ESA's external/terrain; or set EMC2_TERRAIN_DTED)`);
  const wms = await startWmsDouble({ checker: true });
  try {
    await withM0(testInfo, browser, async ({ server, open }) => {
      const live = await LiveClient.open(server.baseUrl);
      await live.subscribe({ workspaces: ['*'] });
      try {
        const imagery = testInfo.outputPath('imagery');
        mkdirSync(imagery, { recursive: true });
        const outPort = await freeUdpPort();
        await terrainGround(server, DTED); // fmv's ground from terrain (M12 F2)
        const values = await fmvSettings(server, (v) => ({
          ...v,
          imageryFolder: imagery,
          wms: { ...v.wms, enabled: true, url: wms.url, layer: 'ita:land', crs: 'EPSG:3857', format: 'image/png', tilePixels: 256, metresPerPixel: 0.25, requestsAtOnce: 12, cacheMegabytes: 250 },
          links: [{ name: OUT_LINK, direction: 'out', mode: 'udp', address: '127.0.0.1', port: outPort }],
        }));
        const outLink = (values.links as State[]).find((l) => l.name === OUT_LINK)!;
        await flyCamera(server, live, outLink.id, { route: [[17.0, 62.40], [17.4, 62.40]], speed: 250, altitude: 750, azimuth: 90, depression: 30, fov: 20, mission: 'ITA reserve' });

        // fmv fetches; ECore refuses each put at the reserve.
        await expect.poll(() => wms.getMaps().length, { timeout: 120_000, message: 'fmv fetches from the WMS' }).toBeGreaterThan(20);
        await expect.poll(async () => (await monitorCache(server))?.driveReserve, { timeout: 60_000, message: 'the Monitor: the last put refused at the reserve' }).toBe(true);
        await expect.poll(async () => (await tiles(server)).notKeeping, { timeout: 30_000, message: 'fmv: not keeping tiles' }).toBe('the drive is nearly full');
        const getMapsThen = wms.getMaps().length;
        await expect.poll(() => wms.getMaps().length, { timeout: 60_000, message: 'still fetching' }).toBeGreaterThan(getMapsThen + 10);
        const cache = await monitorCache(server);
        const counted = await tiles(server);
        testInfo.annotations.push({ type: 'at the reserve', description: `Monitor ${JSON.stringify(cache)}; fmv's tiles ${JSON.stringify(counted)}; GetMap ${wms.getMaps().length}` });
        expect(cache, 'nothing kept').toMatchObject({ entries: 0, bytes: 0, driveReserve: true });
        expect(counted.blocks, 'fmv keeps no block').toBe(0);
        expect(counted.fetched, 'fmv counts what it fetched').toBeGreaterThan(0);

        // What an admin sees: the Monitor's line for fmv.
        const page = await open();
        await page.goto(`${server.baseUrl}/#monitor`);
        const row = page.getByRole('row').filter({ has: page.getByRole('rowheader', { name: 'FMV', exact: true }) });
        await expect(row, 'fmv\'s status on the Monitor').toContainText('not keeping tiles (the drive is nearly full)', { timeout: 20_000 });
        await row.getByRole('button', { name: 'FMV', exact: true }).click();
        await expect(page.getByText(/^Cache: 0 entries, .* · its last put was refused: the data folder's drive has less than 1 GiB free$/), 'the Monitor\'s cache line').toBeVisible({ timeout: 20_000 });
      } finally {
        await live.close();
      }
    }, { serverArgs: [`--emc2.conversions.ffmpeg=${FFMPEG}`, '--emc2.dev.cache-free-bytes=1073741823'] });
  } finally {
    await wms.close();
  }
});
