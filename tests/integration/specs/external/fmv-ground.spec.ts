// Quick run: @plugin-fmv @plugin-terrain @plugin-uav-simulation @streams
// Quick run of this file alone (needs an ffmpeg with h264_mf and the ESA's Sundsvall DTED):
//   $env:EMC2_FMV_FFMPEG = '<an ffmpeg.exe, e.g. tools\ffmpeg\out\ffmpeg.exe of a checkout that built it>'
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'   (or EMC2_TERRAIN_DTED = '<a DTED folder>')
//   node tests/integration/run.mjs --skip-build -- specs/external/fmv-ground.spec.ts
import { existsSync, renameSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import { installPlugins } from '../../lib/plugins.mjs';
import { freeUdpPort } from '../../lib/udp-peer.mjs';
import { pluginState } from '../../lib/udp-ports';
import { fmvSettings, json, startTap, terrainGround, value, type State, type Tap } from '../../lib/uav';

// M12 T1, fmv's part (F2; ADR-0070 points 9 and 10; the fmv brief's functions 51 to 53): fmv's ground comes from
// terrain's server service terrain.heights, no longer from a DTED folder of its own. A uav-simulation camera, 4° wide,
// tracks a point on a hillside in Sundsvall (the ESA's DTED, about 10° there), at the terrain's own height
// there, with "3D models" on and a simulated tank standing on that point. fmv's output link sends to the test's tap.
// Three starts of one server on the same folders:
//   1. with terrain: fmv's status says "Ground: from terrain" and its task's detail "from terrain" with tiles held; ST 0601's frame
//      centre (tags 23 to 25) lies on the hillside at terrain's height, and the tank's model is in the frame (it
//      stands on the ground fmv draws, turned onto its slope);
//   2. terrain left out (its plugin folder hidden): "Ground: no height service", the frame centre at 0 m, and the
//      tank's model, standing at 0 m, far below the frame;
//   3. terrain back: the ground, the frame centre's height and the model as in 1.
// A running plugin cannot be stopped alone (no such endpoint), so "terrain stopped" is a start without it, and "it
// starts" a start with it again. The live Down and Up of terrain.heights while fmv runs, and the model's pitch and
// roll within 2 px on a 20° slope, are PCA-fmv's tests (GroundTest, SlopeTest, ModelRasterTest).
// Skipped, with the reason, without EMC2_FMV_FFMPEG or the DTED. About 3 minutes.

test.describe.configure({ timeout: 600_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const OUT_LINK = 'ITA ground out';
/** The tank on the hillside (T1's terrain part: the 1" nodes round it 145 to 164 m within about 60 m), latitude ≠ longitude. */
const TANK: [number, number] = [17.3194, 62.3726];
const TANK_SIDC = '10061500001202000000';
/** The platform about 900 m south-west of the tank, slowly towards it, 500 m above the tank. */
const ROUTE: [number, number][] = [[17.305, 62.367], [17.3055, 62.3672]];
const ABOVE = 500;
const SPEED = 3;
const FOV = 4;

type Seen = { sets: number; centre: [number, number]; height: number; models: number; status: string; ground: string };

/** terrain's heights at the points, in one request (one lookup per user at a time). */
async function terrainHeights(server: OwnServer, points: Array<[number, number]>): Promise<number[]> {
  const answer = await json(server, 'GET', `/api/plugins/terrain/heights?at=${points.map(([lon, lat]) => `${lon},${lat}`).join(';')}`);
  expect(answer.heights, `terrain's heights at ${JSON.stringify(points)}`).toEqual(points.map(() => expect.any(Number)));
  return answer.heights;
}

/** fmv's rendering compute task in the Monitor, once it has rendered. */
async function renderTask(server: OwnServer): Promise<{ counters: Record<string, number>; details: Record<string, string> } | undefined> {
  const monitor = await json(server, 'GET', '/api/monitor');
  const fmv = (monitor.plugins as State[]).find((p) => p.id === 'fmv');
  return ((fmv?.compute?.tasks ?? []) as Array<{ counters: Record<string, number>; details: Record<string, string> }>)
    .find((t) => t.details?.['render time (median, 10 s)'] !== undefined);
}

async function applied(client: LiveClient, request: { entityType: string; operation: string }): Promise<void> {
  expect(await client.change(request), `${request.entityType} ${request.operation}`).toMatchObject({ outcome: 'applied' });
}

/** The scene, once: the tank, the platform on its route and the camera tracking the tank's point at `height`. */
async function scene(server: OwnServer, live: LiveClient, outLinkId: string, height: number): Promise<string> {
  const layer = createLayer('ITA ground', { workspace: 'simulator.simulation' });
  await applied(live, layer);
  const tank = createSymbol(layer.entityId, 0, { name: 'Tank 1' }) as any;
  tank.data.geometry.coordinates = TANK;
  tank.data.symbol = { standard: 'APP-6D', sidc: TANK_SIDC };
  await applied(live, tank);
  const platform = createSymbol(layer.entityId, 1, { name: 'Hawk 1' }) as any;
  platform.data.geometry.coordinates = ROUTE[0];
  platform.data.symbol = { standard: 'APP-6D', sidc: '10030100001101000000' };
  await applied(live, platform);
  const route = createSymbol(layer.entityId, 2, { name: 'ITA ground route' }) as any;
  route.data = {
    type: 'core.shape', dataType: 'simulator.route', dataSource: 'manual', layerId: layer.entityId,
    geometry: { type: 'LineString', coordinates: ROUTE },
    style: { strokeColor: '#2C784C', strokeWidth: 2, strokeDash: 'dash', pointMarkers: 'circle' },
    properties: { name: 'ITA ground route' }, label: route.data.label,
    extensions: { simulator: { points: [{ speedKind: 'instant', speed: SPEED, altitudeKind: 'instant', altitude: Math.round(height + ABOVE) }, {}], groups: [], end: 'stop' } },
  };
  await applied(live, route);
  await json(server, 'POST', '/api/plugins/simulator/put-on-route', { route: route.entityId, kind: 'single', objects: [platform.entityId] });
  await expect.poll(async () => (await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).outputs as State[], { message: 'the output link on offer' })
    .toContainEqual(expect.objectContaining({ id: `fmv/out-${outLinkId}` }));
  const created = await json(server, 'POST', '/api/plugins/uav-simulation/cameras', {
    platform: platform.entityId, mode: 'trackPoint', point: TANK, pointHeight: Math.round(height), horizontalFov: FOV,
    frameSize: '1280x720', frameRate: 25, mission: 'ITA ground', output: `fmv/out-${outLinkId}`, models: true, modelSoftness: 0,
  });
  const cameraId: string = created.id ?? created.camera?.id;
  expect(cameraId, `the new camera: ${JSON.stringify(created)}`).toEqual(expect.any(String));
  return cameraId;
}

/** Starts the route and the camera if they are not running (after a restart too). */
async function run(server: OwnServer, cameraId: string): Promise<void> {
  const camera = async () => ((await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).cameras as State[]).find((c) => c.id === cameraId)!;
  await json(server, 'POST', '/api/plugins/simulator/routes/start', {});
  if ((await camera()).state !== 'running') await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/start`, {});
  await expect.poll(async () => (await camera()).state, { timeout: 15_000, message: 'the camera runs' }).toBe('running');
}

/**
 * Waits until fmv's status has `ground` and the last ST 0601 sets' frame centre is at `height` (within `within` m),
 * then gives what was seen: the median of the last 25 sets, the models in fmv's last frame, the status and the
 * task's ground detail.
 */
async function seen(server: OwnServer, tap: Tap, ground: RegExp, height: number, within: number): Promise<Seen> {
  await expect.poll(async () => (await pluginState(server, 'fmv')).detail, { timeout: 60_000, message: 'fmv\'s ground in its status' }).toMatch(ground);
  const last = () => tap.sets.filter((s) => s.checksumOk && value(s, 25) !== null).slice(-25);
  const median = (xs: number[]) => [...xs].sort((a, b) => a - b)[Math.floor(xs.length / 2)];
  await expect.poll(() => {
    const sets = last();
    return sets.length < 25 ? Infinity : Math.abs(median(sets.map((s) => value(s, 25) as number)) - height);
  }, { timeout: 90_000, intervals: [1_000], message: `the frame centre at ${height.toFixed(1)} m (tag 25) within ${within} m` }).toBeLessThanOrEqual(within);
  await new Promise((r) => setTimeout(r, 3_000)); // a few frames more, so the Monitor's last frame is one of these
  const sets = last();
  const task = await renderTask(server);
  return {
    sets: tap.sets.length,
    centre: [median(sets.map((s) => value(s, 24) as number)), median(sets.map((s) => value(s, 23) as number))],
    height: median(sets.map((s) => value(s, 25) as number)),
    models: task?.details['models in the last frame'] === undefined ? 0 : Number(task.details['models in the last frame']),
    status: (await pluginState(server, 'fmv')).detail,
    ground: task?.details.ground ?? '(none)',
  };
}

/** The distance in metres between two near points (an equirectangular approximation, ample for tens of metres). */
function metres([lon1, lat1]: [number, number], [lon2, lat2]: [number, number]): number {
  const k = Math.PI / 180;
  const x = (lon2 - lon1) * k * Math.cos(((lat1 + lat2) / 2) * k) * 6_371_000;
  const y = (lat2 - lat1) * k * 6_371_000;
  return Math.hypot(x, y);
}

test('fmv\'s ground from terrain (M12 F2): the frame centre and the tank\'s model on the hillside at terrain\'s height; flat at 0 m with terrain left out, and the ground back when terrain starts again', async ({}, testInfo) => {
  test.skip(FFMPEG === undefined || !existsSync(FFMPEG), `set EMC2_FMV_FFMPEG to an ffmpeg with h264_mf (the MCA's build in tools/ffmpeg); now ${FFMPEG ?? 'unset'}`);
  test.skip(DTED === '' || !existsSync(join(DTED, 'e017', 'n62.dt2')), `${externalMissing('the Sundsvall DTED', DTED)} (the ESA's external/terrain; or set EMC2_TERRAIN_DTED)`);
  const note = (type: string, description: string) => {
    testInfo.annotations.push({ type, description });
    console.log(`${type}: ${description}`);
  };
  await withOwnServers(testInfo, async (folders, start) => {
    installPlugins(folders.pluginsDir);
    const args = [`--emc2.conversions.ffmpeg=${FFMPEG}`];
    const [outPort, nowhere] = [await freeUdpPort(), await freeUdpPort()];
    const tap = await startTap(outPort, nowhere);
    try {
      // 1. With terrain.
      let server = await start(args);
      await terrainGround(server, DTED);
      const [height, ...slope] = await terrainHeights(server, [TANK, ...[[0.0003, 0], [-0.0003, 0], [0, 0.00015], [0, -0.00015]].map(([dx, dy]) => [TANK[0] + dx, TANK[1] + dy] as [number, number])]);
      const across = metres([TANK[0] - 0.0003, TANK[1]], [TANK[0] + 0.0003, TANK[1]]);
      const along = metres([TANK[0], TANK[1] - 0.00015], [TANK[0], TANK[1] + 0.00015]);
      const degrees = (Math.atan(Math.hypot((slope[0] - slope[1]) / across, (slope[2] - slope[3]) / along)) * 180) / Math.PI;
      note('the hillside', `terrain's height at the tank ${height} m; the slope there about ${degrees.toFixed(1)}° (from terrain's heights ${across.toFixed(0)} m apart east to west and ${along.toFixed(0)} m north to south)`);
      expect(degrees, 'a real slope under the tank').toBeGreaterThan(8);

      let live = await LiveClient.open(server.baseUrl);
      await live.subscribe({ workspaces: ['*'] });
      const values = await fmvSettings(server, (v) => ({ ...v, links: [{ name: OUT_LINK, direction: 'out', mode: 'udp', address: '127.0.0.1', port: outPort }] }));
      expect(values.terrainFolder, 'fmv has no terrain folder of its own any more').toBeUndefined();
      const outLink = (values.links as State[]).find((l) => l.name === OUT_LINK)!;
      const cameraId = await scene(server, live, outLink.id, height);
      await run(server, cameraId);

      const withTerrain = await seen(server, tap, /Ground: from terrain/, height, 5);
      note('1. with terrain', JSON.stringify(withTerrain));
      expect(withTerrain.ground, 'the task\'s ground detail').toMatch(/^from terrain, finest \d+ m, \d+ tiles held/);
      expect(metres(withTerrain.centre, TANK), 'the frame centre at the tank (tags 23 and 24)').toBeLessThan(15);
      expect(withTerrain.models, 'the tank\'s model in the frame, on the hillside').toBe(1);
      await live.close();
      await stopOwnServer(server);

      // 2. terrain left out: its plugin folder hidden (ECore skips folders starting with a dot).
      renameSync(join(folders.pluginsDir, 'terrain'), join(folders.pluginsDir, '.terrain'));
      server = await start(args);
      expect((await pluginState(server, 'terrain')).state, 'terrain is not there').toBe('missing');
      await run(server, cameraId);
      const without = await seen(server, tap, /Ground: no height service/, 0, 0.5);
      note('2. without terrain', JSON.stringify(without));
      expect(without.ground, 'the task\'s ground detail').toMatch(/^no height service/);
      expect(metres(without.centre, TANK), 'the frame centre on flat ground at 0 m, beyond the tank along the line of sight').toBeGreaterThan(200);
      expect(without.models, 'the tank\'s model at 0 m, far below the frame').toBe(0);
      await stopOwnServer(server);

      // 3. terrain back.
      renameSync(join(folders.pluginsDir, '.terrain'), join(folders.pluginsDir, 'terrain'));
      server = await start(args);
      await expect.poll(async () => (await json(server, 'GET', '/api/plugins/terrain/status')).state, { timeout: 30_000, message: 'terrain\'s index is built' }).toBe('ready');
      await run(server, cameraId);
      const back = await seen(server, tap, /Ground: from terrain/, height, 5);
      note('3. terrain back', JSON.stringify(back));
      expect(back.ground, 'the task\'s ground detail').toMatch(/^from terrain, finest \d+ m, \d+ tiles held/);
      expect(metres(back.centre, TANK), 'the frame centre at the tank again').toBeLessThan(15);
      expect(back.models, 'the tank\'s model in the frame again').toBe(1);
      expect(tap.sets.filter((s) => !s.checksumOk).length, 'every ST 0601 checksum right').toBe(0);
      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/stop`, {});
      await stopOwnServer(server);
    } finally {
      await tap.close();
    }
  });
});
