// Quick run: @plugin-terrain
// Quick run of this file alone (needs the ESA's GeoServer with the BIL height layer, and its terrain data):
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'
//   node external/geoserver/status.mjs        (start.mjs if it is not running; the one who starts it stops it)
//   node tests/integration/run.mjs --skip-build -- specs/external/terrain-wms.spec.ts
import { expect, test } from '@playwright/test';
import { existsSync, mkdirSync } from 'node:fs';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { mapCentre, withM0, type LonLat } from '../../lib/m0';
import { stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import { installPlugins } from '../../lib/plugins.mjs';
import { reachable } from '../../lib/postgres.mjs';
import { startWmsRelay } from '../../lib/wms-relay.mjs';

// M12 T1, the terrain part: heights from a WMS (ADR-0070 points 1 to 7; PCA-terrain's R1 to R3; brief functions 14,
// 16 and 18), against the ESA's GeoServer and its layer emc2:terrain-sundsvall (external/geoserver/README.md, "A BIL
// height layer": EPSG:4326, BIL32 little endian, NoData -32768), through a relay of the test's own (lib/wms-relay.mjs)
// that records the requests and can make the server go away or hang while GeoServer keeps running.
//   - BIL32 heights at points where latitude ≠ longitude, in WMS 1.3.0 and 1.1.1: the same heights in both, each
//     request's BBOX in its version's axis order; compared with the same SRTM grid read from the ESA's GeoTIFF and
//     DTED level 2 at the same points (point 6): on the grid's nodes the same heights, between them within the
//     heights of the 4 x 4 nodes round the point; a point with its coordinates swapped has none.
//   - The order of the sources (function 16): the finest wins, and on a tie the local file.
//   - Offline from kept tiles: with the server gone and the emcc server restarted, the same heights and height map.
//   - A viewshed "partly without WMS heights": the maps that never come are waited for until 2 s before the time
//     limit, then the next source's heights are used, in the answer and in the panel.
// Not here yet: fmv's ground from terrain (flat when terrain is stopped, back when it starts) and the models on the
// slope, which wait for PCA-fmv's M12 F2.

test.describe.configure({ timeout: 300_000 });

const GEOSERVER = { host: '127.0.0.1', port: 8280, path: '/geoserver/ows' };
const LAYER = 'emc2:terrain-sundsvall';
const GEOTIFF = externalPath('terrain', 'geotiff');
const DTED = externalPath('terrain', 'dted');

/**
 * Points in the layer, latitude ≠ longitude (ADR-0007), on flat ground, slopes and hills round Sundsvall. The first
 * five are on nodes of the 1" grid (two decimals are whole multiples of 36"); the last two are between nodes, where
 * the sources interpolate.
 */
const POINTS: LonLat[] = [
  [17.31, 62.39],
  [16.9, 62.2],
  [17.7, 62.7],
  [17.45, 62.23],
  [16.25, 62.85],
  [17.31937, 62.37261],
  [16.90413, 62.20177],
];
/** The first point with its numbers swapped: 17.31 N, 62.39 E is far outside the layer. */
const SWAPPED: LonLat = [62.39, 17.31];
const NEAR_SUNDSVALL: LonLat = [17.31, 62.39];

test.beforeEach(async () => {
  test.skip(!existsSync(GEOTIFF) || !existsSync(DTED), `${externalMissing('the ESA\'s terrain data', GEOTIFF)} (external/terrain/README.md)`);
  test.skip(!(await reachable(GEOSERVER.host, GEOSERVER.port)), `the ESA's GeoServer does not answer on ${GEOSERVER.host}:${GEOSERVER.port}: node external/geoserver/start.mjs`);
});

async function terrain(server: OwnServer, path: string, body?: unknown): Promise<{ status: number; body: any; millis: number }> {
  const t0 = Date.now();
  const response = await fetch(`${server.baseUrl}/api/plugins/terrain${path}`, body === undefined ? {} : { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const text = await response.text();
  return { status: response.status, body: text === '' ? null : JSON.parse(text), millis: Date.now() - t0 };
}

async function ok(server: OwnServer, path: string, body?: unknown) {
  const answer = await terrain(server, path, body);
  expect(answer.status, `${path}: ${JSON.stringify(answer.body)}`).toBe(200);
  return answer.body;
}

async function setTerrain(server: OwnServer, values: Record<string, unknown>): Promise<void> {
  const url = `${server.baseUrl}/api/settings/plugins/terrain`;
  const current = (await (await fetch(url)).json()).values;
  const response = await fetch(url, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ ...current, ...values }) });
  expect(response.status, `terrain settings: ${await response.clone().text()}`).toBe(200);
}

/** The settings of the WMS source through the relay on `port`. */
function wms(port: number, more: Record<string, unknown> = {}) {
  return { enabled: true, url: `http://127.0.0.1:${port}${GEOSERVER.path}`, layer: LAYER, byteOrder: 'little', noData: -32768, ...more };
}

/** Sets the folder and the WMS, and waits until the index is built and, with the WMS on, its capabilities are read. */
async function sources(server: OwnServer, folder: string, wmsValues: Record<string, unknown> | null): Promise<void> {
  await setTerrain(server, { heightDataFolder: folder, wms: wmsValues ?? { enabled: false } });
  await expect.poll(async () => (await terrain(server, '/status')).body?.state, { timeout: 30_000, message: 'the index is built' }).toBe('ready');
  if (wmsValues !== null) {
    await expect.poll(async () => (await terrain(server, '/status')).body?.wms?.line ?? '', { timeout: 30_000, message: 'the capabilities read' }).toMatch(/^WMS heights: fetching from 127\.0\.0\.1:\d+/);
  }
}

async function heights(server: OwnServer, points: LonLat[]): Promise<Array<number | null>> {
  return (await ok(server, `/heights?at=${points.map(([lon, lat]) => `${lon},${lat}`).join(';')}`)).heights;
}

/** The 4 x 4 nodes of the 1" grid round a point: the two on each side of it along each axis. */
function around([lon, lat]: LonLat): LonLat[] {
  const x = Math.floor(lon * 3600 + 1e-9);
  const y = Math.floor(lat * 3600 + 1e-9);
  const out: LonLat[] = [];
  for (let i = -1; i <= 2; i++) for (let j = -1; j <= 2; j++) out.push([(x + i) / 3600, (y + j) / 3600]);
  return out;
}

/** The numbers of a GetMap request's BBOX. */
function bboxOf(requestLine: string): number[] {
  const bbox = /[?&]bbox=([^&\s]+)/i.exec(requestLine)?.[1];
  expect(bbox, `a BBOX in ${requestLine}`).toBeDefined();
  return decodeURIComponent(bbox!).split(',').map(Number);
}

const getMaps = (lines: string[]) => lines.filter((l) => /[?&]request=GetMap(&|\s|$)/i.test(l));

test('BIL32 heights at points where latitude ≠ longitude in WMS 1.3.0 and 1.1.1: the same heights, each BBOX in its version\'s axis order; on the 1" grid\'s nodes the GeoTIFF\'s heights, between them within the heights of the nodes round them, as the GeoTIFF\'s and DTED\'s; a swapped point has none (M12 T1, ADR-0070 points 1 to 6, function 18)', async ({}, testInfo) => {
  const note = (type: string, description: string) => testInfo.annotations.push({ type, description });
  const byVersion: Record<string, Array<number | null>> = {};
  let geotiff: Array<number | null> = [];
  let dted: Array<number | null> = [];
  let nodes: Array<Array<number | null>> = [];
  for (const version of ['1.3.0', '1.1.1']) {
    const relay = await startWmsRelay(GEOSERVER.host, GEOSERVER.port);
    try {
      await withOwnServers(testInfo, async (folders, start) => {
        installPlugins(folders.pluginsDir, { only: ['terrain'] });
        const server = await start();
        if (version === '1.3.0') {
          // The same grid from the local files, the WMS off.
          await sources(server, GEOTIFF, null);
          geotiff = await heights(server, [...POINTS, SWAPPED]);
          // One lookup at a time per user (function 18's 409): one after another.
          for (const p of POINTS) nodes.push(await heights(server, around(p)));
          await sources(server, DTED, null);
          dted = await heights(server, [...POINTS, SWAPPED]);
        }
        // The WMS alone: a folder with nothing in it.
        const empty = testInfo.outputPath(`no-local-heights-${version}`);
        mkdirSync(empty, { recursive: true });
        await sources(server, empty, wms(relay.port, { version }));
        byVersion[version] = await heights(server, [...POINTS, SWAPPED]);
        const maps = getMaps(relay.requests);
        note(`WMS ${version}`, `${JSON.stringify(byVersion[version])}; ${maps.length} GetMap, e.g. ${maps[0]}`);
        expect(maps.length, 'GetMap requests made').toBeGreaterThan(0);
        for (const line of maps) {
          expect(line, 'the version').toMatch(new RegExp(`[?&]version=${version.replace(/\./g, '\\.')}(&|\\s)`, 'i'));
          expect(line, 'BIL32').toMatch(/[?&]format=application(%2F|\/)bil32(&|\s)/i);
          expect(line, 'the layer').toMatch(/[?&]layers=emc2(%3A|:)terrain-sundsvall(&|\s)/i);
          const [a, b, c, d] = bboxOf(line);
          if (version === '1.3.0') {
            expect(line, '1.3.0: CRS').toMatch(/[?&]crs=EPSG(%3A|:)4326(&|\s)/i);
            // Latitude first: Sundsvall is at 62 to 63 N and 16 to 18 E.
            expect([a, c].every((v) => v > 61.5 && v < 63.5) && [b, d].every((v) => v > 15.5 && v < 18.5), `1.3.0: latitude, longitude: ${line}`).toBe(true);
          } else {
            expect(line, '1.1.1: SRS').toMatch(/[?&]srs=EPSG(%3A|:)4326(&|\s)/i);
            expect([a, c].every((v) => v > 15.5 && v < 18.5) && [b, d].every((v) => v > 61.5 && v < 63.5), `1.1.1: longitude, latitude: ${line}`).toBe(true);
          }
          expect(c - a, 'a square tile of 256 posts, widened by half a post (a 10 m post is 1/11 132 of a degree)').toBeCloseTo((256 * 10) / 111_320, 6);
        }
        const status = await ok(server, '/status');
        note(`the status with WMS ${version}`, JSON.stringify(status.wms));
        await stopOwnServer(server);
      });
    } finally {
      await relay.close();
    }
  }
  note('the GeoTIFF', JSON.stringify(geotiff));
  note('DTED', JSON.stringify(dted));
  expect(byVersion['1.1.1'], 'WMS 1.1.1 gives the heights of 1.3.0, to the millimetre').toEqual(byVersion['1.3.0']);
  const wmsHeights = byVersion['1.3.0'];
  expect(wmsHeights.at(-1), 'the swapped point: no height from the WMS').toBeNull();
  expect(geotiff.at(-1), 'the swapped point: no height from the GeoTIFF').toBeNull();
  for (const [i, p] of POINTS.entries()) {
    expect(wmsHeights[i], `${p}: a height from the WMS`).not.toBeNull();
    // The same SRTM 1" grid, resampled twice on the WMS's way (GeoServer onto the 10 m posts, terrain between the
    // posts): the height lies within the heights of the grid's 4 x 4 nodes round the point, as the GeoTIFF's does.
    const low = Math.min(...(nodes[i] as number[]));
    const high = Math.max(...(nodes[i] as number[]));
    note(`${p}`, `WMS ${wmsHeights[i]} m, GeoTIFF ${geotiff[i]} m, DTED ${dted[i]} m; the 4 x 4 nodes ${low} to ${high} m`);
    expect(nodes[i].every((h) => h !== null), `${p}: the nodes round it`).toBe(true);
    for (const [name, h] of [['WMS', wmsHeights[i]], ['GeoTIFF', geotiff[i]], ['DTED', dted[i]]] as Array<[string, number | null]>) {
      expect(h! >= low - 0.001 && h! <= high + 0.001, `${p}: ${name} ${h} m within the nodes' ${low} to ${high} m`).toBe(true);
    }
    if (i < 5) expect(wmsHeights[i], `${p}, on a node: the node's height, from the WMS as from the GeoTIFF`).toBe(geotiff[i]);
  }
});

test('the order of the sources: the finest wins, a local file on a tie (M12 T1, function 16)', async ({}, testInfo) => {
  const note = (type: string, description: string) => testInfo.annotations.push({ type, description });
  const relay = await startWmsRelay(GEOSERVER.host, GEOSERVER.port);
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      installPlugins(folders.pluginsDir, { only: ['terrain'] });
      const server = await start();
      const circle = { center: NEAR_SUNDSVALL, radius: 2_000 };
      await sources(server, GEOTIFF, null);
      const local = await ok(server, '/heightmap', circle);
      note('the GeoTIFF alone', JSON.stringify({ source: local.source, spacing: local.spacing, level: local.level }));
      expect(local.source, 'the local file').toMatch(/^GeoTIFF /);
      const tie = Math.round(local.spacing);
      expect(Math.abs(tie - local.spacing) / local.spacing, `a WMS level of ${tie} m ties the file's ${local.spacing} m within 1 %`).toBeLessThan(0.01);
      for (const [metresPerPost, expected] of [
        [10, /^WMS 10 m$/],
        [tie, /^GeoTIFF /],
        [100, /^GeoTIFF /],
      ] as Array<[number, RegExp]>) {
        await sources(server, GEOTIFF, wms(relay.port, { metresPerPost }));
        const map = await ok(server, '/heightmap', circle);
        note(`WMS at ${metresPerPost} m`, JSON.stringify({ source: map.source, spacing: map.spacing, wmsTiles: map.wmsTiles, partlyWithoutWmsHeights: map.partlyWithoutWmsHeights, millis: map.millis }));
        expect(map.source, `WMS at ${metresPerPost} m beside the file's ${local.spacing} m`).toMatch(expected);
        expect(map.partlyWithoutWmsHeights ?? false, 'every tile came').toBe(false);
        if (metresPerPost === 10) {
          expect(map.wmsTiles, 'WMS tiles read').toBeGreaterThan(0);
          expect(Math.abs(map.highest.height - local.highest.height), `the highest ground: WMS ${map.highest.height} m, the file ${local.highest.height} m`).toBeLessThanOrEqual(3);
        }
      }
      await stopOwnServer(server);
    });
  } finally {
    await relay.close();
  }
});

test('offline from kept tiles: with the WMS server gone and the emcc server restarted, the same heights and the same height map from the plugin cache; a place never fetched has none (M12 T1, ADR-0070 point 5, function 14)', async ({}, testInfo) => {
  const note = (type: string, description: string) => testInfo.annotations.push({ type, description });
  const relay = await startWmsRelay(GEOSERVER.host, GEOSERVER.port);
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      installPlugins(folders.pluginsDir, { only: ['terrain'] });
      let server = await start();
      const empty = testInfo.outputPath('no-local-heights');
      mkdirSync(empty, { recursive: true });
      await sources(server, empty, wms(relay.port));
      const circle = { center: NEAR_SUNDSVALL, radius: 2_000 };
      const online = await heights(server, POINTS);
      const map = await ok(server, '/heightmap', circle);
      note('online', JSON.stringify({ heights: online, source: map.source, highest: map.highest, wmsTiles: map.wmsTiles }));
      expect(online.every((h) => h !== null), 'every point has a height').toBe(true);
      expect(map.source).toBe('WMS 10 m');
      const fetched = getMaps(relay.requests).length;
      await stopOwnServer(server);

      // The WMS server goes away; the emcc server starts again with the same folders (its plugin cache).
      await relay.cut();
      server = await start();
      await expect.poll(async () => (await terrain(server, '/status')).body?.state, { timeout: 30_000, message: 'the index is built' }).toBe('ready');
      const offline = await heights(server, POINTS);
      const mapOffline = await ok(server, '/heightmap', circle);
      note('offline', JSON.stringify({ heights: offline, source: mapOffline.source, highest: mapOffline.highest, wmsTiles: mapOffline.wmsTiles, partly: mapOffline.partlyWithoutWmsHeights }));
      expect(offline, 'the same heights from the kept tiles').toEqual(online);
      expect({ source: mapOffline.source, highest: mapOffline.highest, partly: mapOffline.partlyWithoutWmsHeights ?? false }, 'the same height map').toEqual({ source: map.source, highest: map.highest, partly: false });
      expect(getMaps(relay.requests).length, 'nothing reached the WMS server').toBe(fetched);
      // A place 40 km away was never fetched: nothing kept, the server away, no local file.
      const never = await terrain(server, '/heights?at=17.95,62.75');
      note('a place never fetched', `${never.status} ${JSON.stringify(never.body)} in ${never.millis} ms`);
      expect(never.body, 'no height').toEqual({ heights: [null] });
      await expect.poll(async () => (await terrain(server, '/status')).body?.wms?.line ?? '', { timeout: 30_000, message: 'the Monitor\'s WMS line' }).toMatch(/^WMS heights: not fetching from 127\.0\.0\.1:\d+ \(/);
      note('the WMS line offline', (await ok(server, '/status')).wms.line);
      await stopOwnServer(server, { expectedLog: [/WMS|wms|terrain/] });
    });
  } finally {
    await relay.close();
  }
});

test('a viewshed "partly without WMS heights": the maps that never come are waited for until 2 s before its time limit, then the local DTED\'s heights are used; the answer and the panel say so (M12 T1, ADR-0070 point 7, function 17)', async ({ browser }, testInfo) => {
  const note = (type: string, description: string) => testInfo.annotations.push({ type, description });
  const relay = await startWmsRelay(GEOSERVER.host, GEOSERVER.port);
  try {
    await withM0(
      testInfo,
      browser,
      async ({ server, open }) => {
        // The capabilities come; every map hangs. The WMS's own time limit (20 s) is longer than the viewshed's (10 s).
        await setTerrain(server, { timeoutSeconds: 10 });
        await sources(server, DTED, wms(relay.port, { timeoutSeconds: 20 }));
        relay.holdGetMap = true;
        const viewshed = { observer: NEAR_SUNDSVALL, observerHeight: 10, targetHeight: 2, maxRange: 3_000 };
        const answer = await terrain(server, '/viewshed', viewshed);
        note('the viewshed', JSON.stringify({ status: answer.status, millis: answer.millis, source: answer.body?.source, level: answer.body?.level, partlyWithoutWmsHeights: answer.body?.partlyWithoutWmsHeights, held: relay.held }));
        expect(answer.status, JSON.stringify(answer.body)).toBe(200);
        expect(relay.held, 'maps asked for and held').toBeGreaterThan(0);
        expect(answer.body.partlyWithoutWmsHeights, 'partly without WMS heights').toBe(true);
        expect(answer.body.areas.length, 'visible ground from the DTED').toBeGreaterThan(0);
        expect(answer.millis, 'waited until 2 s before the 10 s limit').toBeGreaterThanOrEqual(7_500);
        expect(answer.millis, 'answered before the limit').toBeLessThan(10_000);

        // In the browser: the observer picked at the map's centre.
        const page = await open();
        await page.evaluate(([c, r]) => (window as unknown as { __itaProbe: { mapView: { goTo(c: LonLat, r: number): void } } }).__itaProbe.mapView.goTo(c, r), [NEAR_SUNDSVALL, 20] as const);
        const panel = page.getByRole('region', { name: 'Terrain', exact: true }).last();
        await panel.getByLabel('Maximum range (m)').fill('3000');
        const pick = panel.getByRole('button', { name: 'Pick the observer', exact: true });
        await expect(pick).toBeEnabled({ timeout: 15_000 });
        await pick.click();
        const centre = await mapCentre(page);
        const response = page.waitForResponse((r) => r.url().endsWith('/api/plugins/terrain/viewshed') && r.request().method() === 'POST', { timeout: 30_000 });
        await page.mouse.click(centre.x, centre.y);
        const body = await (await response).json();
        note('the viewshed in the browser', JSON.stringify({ source: body.source, partlyWithoutWmsHeights: body.partlyWithoutWmsHeights }));
        await expect(panel.getByLabel('Viewshed result')).toBeVisible({ timeout: 30_000 });
        await expect(panel, 'the panel says so').toContainText('Partly without WMS heights');
        await page.screenshot({ path: testInfo.outputPath('partly-without-wms-heights.png') });
      },
      { probe: true },
    );
  } finally {
    await relay.close();
  }
});
