// Quick run: @plugin-fmv @plugin-mavlink @plugin-uav-simulation @streams
import { expect, test } from '@playwright/test';
import { withM0 } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';
import { json, type State } from '../../lib/uav';
import { freePort, pluginState } from '../../lib/udp-ports';

// M12 T8 (ADR-0058 point 2 as amended, AUH A; fmv brief section 16, functions 62 to 66, PCA-fmv's F5; mavlink brief
// section 10, functions 31 to 33, PCA-mavlink's M2):
//   - a mavlink vehicle whose camera is on and whose videoUri names a port here makes fmv's vehicle link to
//     127.0.0.1:<port>, and its pose channel, which uav-simulation offers as a camera's output;
//   - the camera off stops it; on again makes it again; the mavlink link disabled stops it;
//   - an admin's fmv output link sending to that port refuses it ("port <port> in use by <name>", fmv Degraded), and
//     it is made once the admin's link is off;
//   - mavlink stopped: it stops only with the server, so what is checked is the restart after it: the link is not
//     stored (not in fmv's settings) and mavlink's next announcement makes it again. Its withdrawal at the stop, and
//     fmv's 30 s without an item, are not seen from outside (fmv stops with it).
// About 1.5 minutes.
// With EMC2_FMV_FFMPEG (an ffmpeg with h264_mf) a camera of uav-simulation renders into the vehicle link and an fmv
// input link on the port receives it; without, that part is left out and said so.

test.describe.configure({ timeout: 240_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
const UNCLASSIFIED = { policy: 'NATO', classification: 'UNCLASSIFIED' };
const HOME = { longitude: 17.31, latitude: 62.39, height: 12 };
const note = (what: string) => console.log(`[m12-vehicle-link] ${what}`);

type VehicleRow = { id: string; name: string; port: number; state: string; detail: string; source: string };

async function vehicleLinks(server: OwnServer): Promise<VehicleRow[]> {
  return (await json(server, 'GET', '/api/plugins/fmv/vehicle-links')) as VehicleRow[];
}

/** fmv's entry in `GET /api/monitor` (its compute tasks under `compute`). */
async function fmvMonitor(server: OwnServer): Promise<State> {
  const monitor = await (await fetch(`${server.baseUrl}/api/monitor`)).json();
  return (monitor.plugins as State[]).find((p) => p.id === 'fmv')!;
}

async function mavlink(server: OwnServer, change: (links: State[]) => State[]): Promise<State[]> {
  const { values } = await json(server, 'GET', '/api/settings/plugins/mavlink');
  await json(server, 'PUT', '/api/settings/plugins/mavlink', { ...values, links: change((values.links ?? []) as State[]) });
  return (await json(server, 'GET', '/api/settings/plugins/mavlink')).values.links as State[];
}

async function fmv(server: OwnServer, change: (values: State) => State): Promise<State> {
  const { values } = await json(server, 'GET', '/api/settings/plugins/fmv');
  await json(server, 'PUT', '/api/settings/plugins/fmv', change(values));
  return (await json(server, 'GET', '/api/settings/plugins/fmv')).values;
}

/** The vehicle's camera, changed; the settings' ids kept (a PUT without them would make new vehicles). */
function camera(links: State[], change: (camera: State) => State): State[] {
  return links.map((l) => (l.name !== 'ita-t8' ? l : { ...l, vehicles: (l.vehicles as State[]).map((v) => ({ ...v, camera: change(v.camera as State) })) }));
}

async function expectRow(server: OwnServer, what: string, expected: Partial<VehicleRow> | null): Promise<VehicleRow[]> {
  await expect.poll(async () => {
    const rows = await vehicleLinks(server);
    if (expected === null) return rows.length === 0 ? 'none' : JSON.stringify(rows);
    return rows.length === 1 && Object.entries(expected).every(([k, v]) => (rows[0] as any)[k] === v) ? 'as expected' : JSON.stringify(rows);
  }, { timeout: 20_000, intervals: [250], message: what }).toBe(expected === null ? 'none' : 'as expected');
  const rows = await vehicleLinks(server);
  note(`${what}: ${JSON.stringify(rows)}`);
  return rows;
}

test('M12 T8: a vehicle\'s camera makes fmv\'s vehicle link to its port and its pose channel; camera off, the link disabled or mavlink stopped stop it; a port in use is refused', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async (m0) => {
    let server = m0.server;
    const port = await freePort();
    const linkPort = await freePort([port]);
    note(`video port ${port}, mavlink link port ${linkPort}${FFMPEG === undefined ? '; no EMC2_FMV_FFMPEG: no rendering' : ''}`);
    if (FFMPEG !== undefined) {
      // An fmv input link on the vehicle's port: what the vehicle link sends arrives there
      await fmv(server, (v) => ({ ...v, links: [{ name: 'ita-t8-in', direction: 'in', mode: 'udp', port }] }));
    }

    // A vehicle with its camera on and videoUri a bare port here
    await mavlink(server, () => [{
      name: 'ita-t8', transport: 'udp', listen: { address: '127.0.0.1', port: linkPort }, host: '127.0.0.1', port: 9,
      vehicles: [{ name: 'Eagle 1', systemId: 1, kind: 'multirotor', label: UNCLASSIFIED, home: HOME,
        camera: { on: true, widestFieldOfView: 60, narrowestFieldOfView: 5, videoUri: String(port) } }],
    }]);
    const [made] = await expectRow(server, 'camera on: the vehicle link', { name: 'Eagle 1', port, source: 'mavlink' });
    expect(['waiting', 'stopped', 'rendering'], `its chip (${made.detail})`).toContain(made.state);

    // Its pose channel, offered as a camera's output; the Monitor's task; mavlink's detail
    const outputs = (await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).outputs as State[];
    note(`uav-simulation's outputs: ${JSON.stringify(outputs)}`);
    const channel = outputs.find((o) => String(o.name).includes('Eagle 1 (vehicle)'));
    expect(channel, 'the vehicle link\'s pose channel among the outputs').toBeDefined();
    await expect.poll(async () => (await pluginState(server, 'fmv')).detail, { message: 'the status names the vehicle link' }).toContain('Eagle 1 (vehicle)');
    note(`fmv: ${(await pluginState(server, 'fmv')).detail}`);
    await expect.poll(async () => JSON.stringify((await pluginState(server, 'mavlink')).tasks), { message: 'mavlink\'s detail' })
      .toContain(`announced to fmv at 127.0.0.1:${port}`);

    if (FFMPEG !== undefined) {
      // A camera on the vehicle, its output the vehicle link: it renders, and the input link on the port receives it
      const objectOf = async () => {
        const links = (await json(server, 'GET', '/api/plugins/mavlink/vehicles')).links as State[];
        return ((links.find((l) => l.name === 'ita-t8')?.vehicles ?? []) as State[])[0]?.object as string | undefined;
      };
      await expect.poll(objectOf, { message: 'GET vehicles: the vehicle\'s object' }).toEqual(expect.any(String));
      const object = (await objectOf())!;
      const created = await json(server, 'POST', '/api/plugins/uav-simulation/cameras', {
        platform: object, mode: 'fixed', azimuth: 90, depression: 30, horizontalFov: 40,
        frameSize: '1280x720', frameRate: 25, mission: 'ITA vehicle', output: channel!.id,
      });
      const cameraId: string = created.id ?? created.camera?.id;
      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/start`, {});
      await expectRow(server, 'the camera on the vehicle', { name: 'Eagle 1', state: 'rendering' });
      // The Monitor: the link's render task (from the first pose), as an admin's link's
      const marked = `vehicle to 127.0.0.1:${port}, announced by mavlink`;
      await expect.poll(async () => JSON.stringify((await fmvMonitor(server)).compute ?? null), { message: `the Monitor's compute tasks: "${marked}"` }).toContain(marked);
      await expect.poll(async () => ((await json(server, 'GET', '/api/plugins/fmv/streams')) as State[]).find((s) => s.name === 'ita-t8-in')?.state,
        { timeout: 60_000, message: 'the input link on the port receives the vehicle link' }).toBe('live');
      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/stop`, {});
    }

    // The camera off stops it; on again makes it again
    await mavlink(server, (links) => camera(links, (c) => ({ ...c, on: false })));
    await expectRow(server, 'camera off', null);
    await expect.poll(async () => {
      const m = await fmvMonitor(server);
      return JSON.stringify([m.compute ?? null, m.tasks]);
    }, { message: 'its render and send tasks gone' }).not.toMatch(new RegExp(`vehicle to 127\\.0\\.0\\.1:${port}|send-vehicle-${made.id}`));
    await expect.poll(async () => JSON.stringify((await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).outputs), { message: 'its pose channel gone' })
      .not.toContain(`fmv/vehicle-${made.id}`);
    await mavlink(server, (links) => camera(links, (c) => ({ ...c, on: true })));
    await expectRow(server, 'camera on again', { name: 'Eagle 1', port });

    // The mavlink link disabled stops it
    await mavlink(server, (links) => links.map((l) => ({ ...l, enabled: false })));
    await expectRow(server, 'the mavlink link disabled', null);
    await mavlink(server, (links) => links.map((l) => ({ ...l, enabled: true })));
    await expectRow(server, 'the mavlink link enabled', { name: 'Eagle 1', port });

    // A port in use: an admin's output link sending to it comes first
    await fmv(server, (v) => ({ ...v, links: [...((v.links ?? []) as State[]), { name: 'ita-t8-out', direction: 'out', mode: 'udp', address: '127.0.0.1', port }] }));
    await expectRow(server, 'an admin\'s link on the port', { name: 'Eagle 1', state: 'refused', detail: `port ${port} in use by ita-t8-out` });
    await expect.poll(async () => (await pluginState(server, 'fmv')).state, { message: 'a refusal is a fault: fmv Degraded' }).toBe('DEGRADED');
    note(`fmv refused: ${(await pluginState(server, 'fmv')).detail}`);
    await fmv(server, (v) => ({ ...v, links: ((v.links ?? []) as State[]).map((l) => (l.name === 'ita-t8-out' ? { ...l, enabled: false } : l)) }));
    const [after] = await expectRow(server, 'the admin\'s link off', { name: 'Eagle 1', port });
    expect(after.state, 'made once the reason goes').not.toBe('refused');

    // mavlink stopped (the server's stop): not stored; the next announcement after the restart makes it again
    ({ server } = await m0.restart());
    const started = Date.now();
    await expectRow(server, 'after the restart', { name: 'Eagle 1', port });
    note(`made again ${Date.now() - started} ms after the restart`);
    const stored = JSON.stringify((await json(server, 'GET', '/api/settings/plugins/fmv')).values.links ?? []);
    expect(stored, 'the vehicle link not in fmv\'s settings').not.toContain('Eagle 1');
  }, { serverArgs: FFMPEG === undefined ? [] : [`--emc2.conversions.ffmpeg=${FFMPEG}`] });
});
