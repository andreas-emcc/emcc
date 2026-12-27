// Quick run: @plugin-fmv @plugin-uav-simulation @streams
// Quick run of this file alone (needs an ffmpeg with h264_mf and the ESA's Sundsvall DTED):
//   $env:EMC2_FMV_FFMPEG = '<an ffmpeg.exe>'; $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'
//   node tests/integration/run.mjs --skip-build -- specs/external/fmv-admin-models.spec.ts
import { copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';
import { root } from '../../lib/server.mjs';
import { freeUdpPort } from '../../lib/udp-peer.mjs';
import { fmvSettings, json, type State, terrainGround } from '../../lib/uav';

// The admin's 3D models folder (M11 T1; C9, CR-0063, ADR-0067 point 10), read once at ECore's start:
//   - with the files written into settings/models/ and a restart, the Monitor's 3D models list the admin's tank.glb
//     in place of the shipped tank (it is the shipped fighter's file, so its size is the fighter's), the admin's new
//     ita-boat.glb, and the refusals: a file over 4 MiB, a file that is not glTF, and a models.json rule naming a model
//     the library lacks; the start's log line counts them;
//   - fmv's video draws the admin's model for a symbol the shipped table leaves out: a uav-simulation camera with
//     "3D models" on tracks a sea-surface combatant (symbol set 30), which the admin's rule gives ita-boat: one model in
//     the frame; a sea-surface symbol no rule names, beside it in view, is not kept (the pose's tracks: 1).
// The models' files are the shipped ones of server/ecore (emcc's own and CC0; server/README.md), copied.

test.describe.configure({ timeout: 600_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const SHIPPED = join(root, 'server', 'ecore', 'src', 'main', 'resources', 'dev', 'emcc', 'ecore', 'plugin', 'model3d');
const OUT_LINK = 'ITA models out';
/** The combatant, over the sea east of Sundsvall (the DTED 0 m), latitude ≠ longitude, and the platform about 760 m south-west at 300 m (fmv-model-softness's scene). */
const SHIP: [number, number] = [17.65, 62.3];
const ROUTE: [number, number][] = [[17.64, 62.295], [17.645, 62.2975]];

type Models = { folder: string | null; state: string; shipped: number; admins: number; rules: number; models: Array<{ id: string; source: string; length: number; width: number; height: number; bytes: number }>; refused: Array<{ what: string; reason: string }> };

async function models(server: OwnServer): Promise<Models> {
  return (await json(server, 'GET', '/api/monitor')).core.models as Models;
}

type ComputeTask = { counters: Record<string, number>; details: Record<string, string> };

/** fmv's rendering compute task (the Monitor's plugins[fmv].compute.tasks, the one with a render time), once it has rendered. */
async function renderTask(server: OwnServer): Promise<ComputeTask | undefined> {
  const monitor = await json(server, 'GET', '/api/monitor');
  const fmv = (monitor.plugins as State[]).find((p) => p.id === 'fmv');
  return ((fmv?.compute?.tasks ?? []) as ComputeTask[]).find((t) => t.details?.['render time (median, 10 s)'] !== undefined);
}

/** The models in fmv's last frame: its task's detail, which shows only once models were drawn (0 before). */
async function modelsInLastFrame(server: OwnServer): Promise<number | null> {
  const task = await renderTask(server);
  if (task === undefined) return null;
  const detail = task.details['models in the last frame'];
  return detail === undefined ? 0 : Number(detail);
}

test('the admin\'s 3D models folder (C9, CR-0063): after a restart the Monitor lists the admin\'s tank in place of the shipped one, a new model and three refusals; fmv draws the new model for a sea-surface symbol the shipped table leaves out, and none for one no rule names', async ({ browser }, testInfo) => {
  test.skip(FFMPEG === undefined || !existsSync(FFMPEG), `set EMC2_FMV_FFMPEG to an ffmpeg with h264_mf (the MCA's build in tools/ffmpeg); now ${FFMPEG ?? 'unset'}`);
  test.skip(DTED === '' || !existsSync(join(DTED, 'e017', 'n62.dt2')), `${externalMissing('the Sundsvall DTED', DTED)} (the ESA's external/terrain; or set EMC2_TERRAIN_DTED)`);
  await withM0(testInfo, browser, async (m0) => {
    const first = await models(m0.server);
    testInfo.annotations.push({ type: 'before the folder', description: JSON.stringify({ ...first, models: first.models.map((m) => m.id) }) });
    expect(first.models.map((m) => m.id), 'the shipped models').toEqual(['tank', 'truck', 'helicopter', 'fighter']);
    expect(first.admins, 'none of the admin\'s').toBe(0);
    const shippedFighter = first.models.find((m) => m.id === 'fighter')!;
    const shippedTank = first.models.find((m) => m.id === 'tank')!;

    // The folder, then a restart.
    const folder = join(m0.server.emccFolder, 'settings', 'models');
    mkdirSync(folder, { recursive: true });
    copyFileSync(join(SHIPPED, 'fighter.glb'), join(folder, 'tank.glb'));
    copyFileSync(join(SHIPPED, 'truck.glb'), join(folder, 'ita-boat.glb'));
    writeFileSync(join(folder, 'too-large.glb'), Buffer.alloc(5 * 1024 * 1024));
    writeFileSync(join(folder, 'not-gltf.glb'), 'this is not a glTF file\n');
    writeFileSync(join(folder, 'README.txt'), 'left alone\n');
    writeFileSync(join(folder, 'models.json'), JSON.stringify({
      version: 1,
      symbols: [
        { symbolSet: '30', entity: '12', model: 'ita-boat', comment: 'sea-surface combatants' },
        { symbolSet: '30', entity: '15', model: 'no-such-model' },
      ],
    }, null, 2));
    const { server } = await m0.restart();

    const after = await models(server);
    testInfo.annotations.push({ type: 'after the folder', description: JSON.stringify(after) });
    expect(after.state, 'the folder read').toBe('READ');
    expect(after.models.map((m) => m.id), 'the shipped ids, then the admin\'s new ones').toEqual(['tank', 'truck', 'helicopter', 'fighter', 'ita-boat']);
    const tank = after.models.find((m) => m.id === 'tank')!;
    expect(tank.source, 'the admin\'s tank').not.toBe(first.models.find((m) => m.id === 'tank')!.source);
    expect([tank.length, tank.width, tank.height], 'the admin\'s tank is the fighter\'s file').toEqual([shippedFighter.length, shippedFighter.width, shippedFighter.height]);
    expect(tank.length, 'not the shipped tank').not.toBe(shippedTank.length);
    const boat = after.models.find((m) => m.id === 'ita-boat')!;
    expect(boat.source, 'the admin\'s boat, from the folder').toBe(tank.source);
    expect(after.rules, 'the rules kept').toBe(1);
    const refused = Object.fromEntries(after.refused.map((r) => [r.what, r.reason]));
    expect(Object.keys(refused).sort(), 'the refusals').toEqual(['models.json/symbols/1', 'not-gltf.glb', 'too-large.glb']);
    expect(refused['models.json/symbols/1'], 'the rule naming a missing model').toMatch(/no-such-model/);
    const log = readFileSync(server.logFile, 'utf8');
    // The replaced tank counts as the admin's: 3 shipped, 2 of the admin's.
    expect([after.shipped, after.admins], 'the Monitor\'s counts').toEqual([3, 2]);
    expect(log, 'the start\'s line').toMatch(/3D models: 3 shipped, 2 of the admin's, 1 rules \(folder settings[\\/]models, READ\): \[tank, truck, helicopter, fighter, ita-boat\]/);
    for (const what of ['too-large.glb', 'not-gltf.glb', 'models.json/symbols/1']) expect(log, `${what} refused in the log`).toContain(`3D models: ${what} is refused`);
    expect(log, 'the readme left alone').not.toContain('README.txt');

    // fmv draws the admin's model for a sea-surface combatant: the softness spec's scene (over the sea east of
    // Sundsvall, where the DTED is 0 m and no imagery is set, so the ground is flat), a camera 4° wide tracking it.
    const live = await LiveClient.open(server.baseUrl);
    await live.subscribe({ workspaces: ['*'] });
    try {
      const imagery = testInfo.outputPath('imagery');
      mkdirSync(imagery, { recursive: true });
      const outPort = await freeUdpPort();
      await terrainGround(server, DTED); // fmv's ground from terrain (M12 F2)
      const values = await fmvSettings(server, (v) => ({ ...v, imageryFolder: imagery, links: [{ name: OUT_LINK, direction: 'out', mode: 'udp', address: '127.0.0.1', port: outPort }] }));
      const outLink = (values.links as State[]).find((l) => l.name === OUT_LINK)!;

      const layer = createLayer('ITA ships', { workspace: 'simulator.simulation' });
      expect((await live.change(layer)).outcome).toBe('applied');
      const symbol = (sidc: string, name: string, at: [number, number], index: number) => {
        const r = createSymbol(layer.entityId, index, { name }) as any;
        r.data.symbol = { standard: 'APP-6D', sidc };
        r.data.geometry.coordinates = at;
        return r;
      };
      const combatant = symbol('10033000001200000000', 'ITA combatant', SHIP, 0);
      // A sea-surface symbol no rule names (entity 14), 15 m east of it, in view too.
      const other = symbol('10033000001400000000', 'ITA other ship', [SHIP[0] + 0.0003, SHIP[1]], 1);
      const platform = symbol('10030100001101000000', 'Hawk 1', ROUTE[0], 2);
      for (const r of [combatant, other, platform]) expect((await live.change(r)).outcome).toBe('applied');
      const route = createSymbol(layer.entityId, 3, { name: 'ITA models route' }) as any;
      route.data = {
        type: 'core.shape', dataType: 'simulator.route', dataSource: 'manual', layerId: layer.entityId,
        geometry: { type: 'LineString', coordinates: ROUTE },
        style: { strokeColor: '#2C784C', strokeWidth: 2, strokeDash: 'dash', pointMarkers: 'circle' },
        properties: { name: 'ITA models route' }, label: route.data.label,
        extensions: { simulator: { points: [{ speedKind: 'instant', speed: 5, altitudeKind: 'instant', altitude: 300 }, {}], groups: [], end: 'stop' } },
      };
      expect((await live.change(route)).outcome).toBe('applied');
      await json(server, 'POST', '/api/plugins/simulator/put-on-route', { route: route.entityId, kind: 'single', objects: [platform.entityId] });
      await expect.poll(async () => (await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).outputs as State[], { message: 'the output link on offer' })
        .toContainEqual(expect.objectContaining({ id: `fmv/out-${outLink.id}` }));
      const created = await json(server, 'POST', '/api/plugins/uav-simulation/cameras', {
        platform: platform.entityId, mode: 'trackObject', target: combatant.entityId, horizontalFov: 4,
        frameSize: '1280x720', frameRate: 25, mission: 'ITA models', output: `fmv/out-${outLink.id}`, models: true, modelSoftness: 0,
      });
      const cameraId: string = created.id ?? created.camera?.id;
      await json(server, 'POST', '/api/plugins/simulator/routes/start', {});
      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/start`, {});
      const camera = async () => ((await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).cameras as State[]).find((c) => c.id === cameraId)!;
      await expect.poll(async () => (await camera()).state, { timeout: 15_000, message: 'the camera runs' }).toBe('running');

      await expect.poll(() => modelsInLastFrame(server), { timeout: 60_000, message: 'the admin\'s model in the frame' }).toBe(1);
      const task = (await renderTask(server))!;
      const cam = await camera();
      testInfo.annotations.push({ type: 'fmv\'s task', description: JSON.stringify({ counters: task.counters, details: task.details }) });
      testInfo.annotations.push({ type: 'the camera', description: `poseTracks ${cam.poseTracks}` });
      // Both ships are in view; only the combatant has a model (the admin's rule), so only it is kept and drawn.
      expect(cam.poseTracks, 'the tracks in the pose: the combatant only').toBe(1);
      expect(task.counters['models drawn'] ?? 0, 'models drawn').toBeGreaterThan(0);
      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/stop`, {});
    } finally {
      await live.close();
    }
  }, { serverArgs: [`--emc2.conversions.ffmpeg=${FFMPEG}`] });
});
