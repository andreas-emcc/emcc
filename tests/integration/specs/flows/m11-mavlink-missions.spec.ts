// Quick run: @plugin-mavlink @plugin-simulator
import { expect, test, type Page, type TestInfo } from '@playwright/test';
import { withM0, visibleMap } from '../../lib/m0';
import { decodePng } from '../../lib/png.mjs';
import {
  CMD, commandLong, FRAME, heartbeat, MISSION_RESULT, MISSION_STATE, missionCurrentOf, missionTarget, MSG, PX4, RESULT, startController,
} from '../../lib/mavlink.mjs';
import type { OwnServer } from '../../lib/own-server';
import { json, type State } from '../../lib/uav';
import { freePort, pluginState } from '../../lib/udp-ports';

// MAVLink K5, missions (M11 T1; ADR-0069, the brief docs/plugins/briefs/mavlink.md function 15 and 26,
// plugins/mavlink/README.md) with the ITA's own controller (lib/mavlink.mjs; no QGroundControl):
//   - an upload with MISSION_COUNT and MISSION_ITEM_INT, the vehicle asking again for an item not answered; it
//     holds QGroundControl's camera items 530, 205 and 531 (owner ARG); the download gives it back; an item the
//     plugin does not take refuses the upload whole and keeps the mission;
//   - GET vehicles' mission and GET vehicles/{id}/mission, positions in longitude, latitude order, heights HAE;
//   - a disarmed vehicle on the ground takes AUTO.MISSION and MISSION_START and waits in Mission mode until it is
//     armed (owner ARH); then it flies the mission: MISSION_ITEM_REACHED per position item, MISSION_CURRENT, and
//     lands;
//   - kept across a restart, not running;
//   - the Vehicles panel's Mission column and its switch "Show missions on the map", which draws the overlay.

test.describe.configure({ timeout: 300_000 });

const UNCLASSIFIED = { policy: 'NATO', classification: 'UNCLASSIFIED' };
const HOME = { longitude: 17.31, latitude: 62.39, height: 12 };
const WP1 = { lon: 17.3115, lat: 62.3905 };
const WP2 = { lon: 17.31, lat: 62.391 };

/** The plan: camera mode, take-off to 20 m, gimbal, zoom, two waypoints, land (heights above home). */
const PLAN = [
  { command: CMD.SET_CAMERA_MODE, params: [0, 1] },
  { command: CMD.NAV_TAKEOFF, frame: FRAME.GLOBAL_RELATIVE_ALT_INT, lat: HOME.latitude, lon: HOME.longitude, z: 20 },
  { command: CMD.DO_MOUNT_CONTROL, params: [-45, 0, 0, 0], z: 2 },
  { command: CMD.SET_CAMERA_ZOOM, params: [2, 50] },
  { command: CMD.NAV_WAYPOINT, frame: FRAME.GLOBAL_RELATIVE_ALT_INT, ...WP1, z: 20 },
  { command: CMD.NAV_WAYPOINT, frame: FRAME.GLOBAL_RELATIVE_ALT_INT, ...WP2, z: 25 },
  { command: CMD.NAV_LAND, frame: FRAME.GLOBAL_RELATIVE_ALT_INT, ...WP2, z: 0 },
];
const POSITION_ITEMS = [1, 4, 5, 6];

async function vehicles(server: OwnServer): Promise<State[]> {
  return (await json(server, 'GET', '/api/plugins/mavlink/vehicles')).links as State[];
}

async function hawk(server: OwnServer): Promise<State> {
  return (await vehicles(server)).find((l) => l.name === 'ita-mission')!.vehicles[0];
}

async function counter(server: OwnServer, name: string): Promise<number> {
  return (await pluginState(server, 'mavlink')).tasks.find((t) => t.name.includes('ita-mission'))?.counters[name] ?? 0;
}

/** An annotation, also printed (the run's log keeps it). */
function note(testInfo: TestInfo, type: string, description: string): void {
  testInfo.annotations.push({ type, description });
  console.log(`m11-mavlink-missions: ${type}: ${description}`);
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

async function vehiclesPanel(page: Page) {
  const tab = page.getByRole('tablist', { name: 'Views' }).getByRole('tab', { name: 'Simulation', exact: true });
  await tab.click();
  await expect(tab).toHaveAttribute('aria-selected', 'true');
  const toggle = page.locator('section.panel > header .panel-toggle', { hasText: 'Vehicles' }).filter({ visible: true }).first();
  await expect(toggle).toBeVisible();
  if ((await toggle.getAttribute('aria-expanded')) === 'false') await toggle.click();
  return page.getByRole('region', { name: 'Link ita-mission' });
}

/** Pixels of the overlay's line colour (#b8007a, the UXA's magenta) in the visible map. */
async function lineColourPixels(page: Page): Promise<number> {
  const image = decodePng(await page.screenshot({ clip: await visibleMap(page) }));
  let n = 0;
  for (let y = 0; y < image.height; y++) {
    for (let x = 0; x < image.width; x++) {
      const [r, g, b] = image.pixel(x, y);
      if (Math.abs(r - 0xb8) <= 12 && Math.abs(g - 0x00) <= 12 && Math.abs(b - 0x7a) <= 12) n++;
    }
  }
  return n;
}

test('MAVLink K5: a mission uploaded with the camera items, run from Mission mode set while disarmed, kept across a restart not running, with the panel\'s Mission column and overlay', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async (m0) => {
    let server = m0.server;
    const linkPort = await freePort();
    const controller = await startController({ linkPort });
    const beat = setInterval(() => void controller.send(MSG.HEARTBEAT, heartbeat()), 1_000);
    try {
      await json(server, 'PUT', '/api/settings/plugins/mavlink', {
        links: [{
          name: 'ita-mission', transport: 'udp', listen: { address: '127.0.0.1', port: linkPort }, host: '127.0.0.1', port: controller.port,
          vehicles: [{ name: 'Hawk', systemId: 1, kind: 'multirotor', label: UNCLASSIFIED, home: HOME, camera: { on: false } }],
        }],
      });
      await expect.poll(async () => (await vehicles(server)).find((l) => l.name === 'ita-mission')?.heard, { timeout: 30_000, message: 'the controller heard' }).toBe(true);
      const id = (await hawk(server)).id as string;
      expect(await hawk(server), 'no mission yet').toMatchObject({ mission: { count: 0, current: null } });

      // Upload, not handed over (an upload flies nothing); the vehicle asks again for item 2.
      const uploaded = await controller.uploadMission(1, PLAN, { ignoreOnce: 2 });
      note(testInfo, 'upload', JSON.stringify(uploaded));
      expect(uploaded.type, 'MISSION_ACK').toBe(MISSION_RESULT.ACCEPTED);
      expect(uploaded.requests, 'items asked in turn, item 2 twice').toEqual([0, 1, 2, 2, 3, 4, 5, 6]);
      expect(uploaded.askedAgainAfter!, 'asked again after about 1.5 s').toBeGreaterThan(1_000);
      expect(uploaded.askedAgainAfter!).toBeLessThan(3_500);
      expect(await counter(server, 'missions uploaded'), 'the counter').toBe(1);
      // GET vehicles can lag the MISSION_ACK by up to a second (as the hand-over, K4): polled, the lag recorded.
      const acked = Date.now();
      await expect.poll(async () => (await hawk(server)).mission.count, { timeout: 10_000, intervals: [100], message: 'GET vehicles: the mission' }).toBe(7);
      note(testInfo, 'GET vehicles after the MISSION_ACK', `${Date.now() - acked} ms`);
      const first = await hawk(server);
      expect(first.mission, 'GET vehicles: the mission').toMatchObject({ count: 7, current: 0 });

      // GET vehicles/{id}/mission: [longitude, latitude], heights above the ellipsoid (home 12 m + relative).
      const mission = await json(server, 'GET', `/api/plugins/mavlink/vehicles/${encodeURIComponent(id)}/mission`);
      note(testInfo, 'GET mission', JSON.stringify(mission));
      expect(mission).toMatchObject({ vehicle: id, version: first.mission.version, current: 0 });
      expect(mission.items.map((i: State) => i.command), 'the items, camera items included').toEqual(PLAN.map((p) => p.command));
      expect(mission.items.map((i: State) => i.seq)).toEqual([0, 1, 2, 3, 4, 5, 6]);
      for (const seq of [0, 2, 3]) expect(mission.items[seq], `item ${seq} has no point`).toMatchObject({ position: null, height: null });
      expect(mission.items[4].position[0], 'longitude first').toBeCloseTo(WP1.lon, 6);
      expect(mission.items[4].position[1]).toBeCloseTo(WP1.lat, 6);
      expect(mission.items[4].height, 'HAE').toBeCloseTo(HOME.height + 20, 3);
      expect(mission.items[5].height).toBeCloseTo(HOME.height + 25, 3);

      // The download gives the plan back.
      const down = await controller.downloadMission(1);
      expect(down.map((i) => i.command)).toEqual(PLAN.map((p) => p.command));
      expect(down[2].params[0], 'the gimbal pitch kept').toBeCloseTo(-45, 3);
      expect(down[3].params[1], 'the zoom kept').toBeCloseTo(50, 3);
      expect(down[4].lat).toBeCloseTo(WP1.lat, 6);
      expect(down[4].lon).toBeCloseTo(WP1.lon, 6);

      // An item the plugin does not take refuses the upload whole; the mission stays.
      const refused = await controller.uploadMission(1, [PLAN[1], { command: CMD.NAV_LOITER_TO_ALT, frame: FRAME.GLOBAL_RELATIVE_ALT_INT, ...WP1, z: 30 }]);
      expect(refused.type, 'NAV_LOITER_TO_ALT refused').toBe(MISSION_RESULT.UNSUPPORTED);
      await sleep(2_000); // past GET vehicles' lag, so an unchanged mission is not just an old answer
      expect((await hawk(server)).mission, 'the mission kept').toEqual(first.mission);
      expect(await counter(server, 'missions uploaded')).toBe(1);

      // Handed over and disarmed on the ground: AUTO.MISSION and MISSION_START are taken; it waits in Mission mode.
      await json(server, 'POST', `/api/plugins/mavlink/vehicles/${encodeURIComponent(id)}/hand-over`, {});
      let t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.DO_SET_MODE, 1, [1, PX4.AUTO, PX4.AUTO_MISSION]));
      await expect.poll(() => controller.acks(1, CMD.DO_SET_MODE, t).map((a) => a.result), { timeout: 10_000, message: 'AUTO.MISSION disarmed' }).toEqual([RESULT.ACCEPTED]);
      t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.MISSION_START, 1, [0, 0]));
      await expect.poll(() => controller.acks(1, CMD.MISSION_START, t).map((a) => a.result), { timeout: 10_000, message: 'MISSION_START disarmed' }).toEqual([RESULT.ACCEPTED]);
      await sleep(3_000);
      expect(await hawk(server), 'waiting in Mission mode').toMatchObject({ mode: 'Mission', armed: false, onGround: true });

      // Armed: it flies the mission.
      const run = Date.now();
      t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]));
      await expect.poll(() => controller.acks(1, CMD.COMPONENT_ARM_DISARM, t).map((a) => a.result), { timeout: 10_000, message: 'armed' }).toEqual([RESULT.ACCEPTED]);
      const reached = () => controller.heard(1, MSG.MISSION_ITEM_REACHED, run).map((f) => f.payload.readUInt16LE(0));
      await expect.poll(reached, { timeout: 30_000, message: 'take-off reached' }).toContain(1);
      expect((await hawk(server)).onGround, 'in the air').toBe(false);
      await expect.poll(reached, { timeout: 60_000, message: 'MISSION_ITEM_REACHED for each position item' }).toEqual(POSITION_ITEMS);
      const currents = controller.heard(1, MSG.MISSION_CURRENT, run).map(missionCurrentOf);
      expect(currents.some((c) => c.state === MISSION_STATE.ACTIVE && c.total === 7), 'MISSION_CURRENT active').toBe(true);
      expect(new Set(currents.map((c) => c.missionId)), 'mission_id 0').toEqual(new Set([0]));
      const seqs = currents.map((c) => c.seq);
      expect(seqs.every((s, i) => i === 0 || s >= seqs[i - 1]), 'the current item only goes forward').toBe(true);
      expect(seqs.at(-1), 'at the land item').toBe(6);
      await expect.poll(async () => (await hawk(server)).onGround, { timeout: 60_000, message: 'landed' }).toBe(true);
      note(testInfo, 'the run', `reached ${JSON.stringify(reached())} in ${Math.round((Date.now() - run) / 1000)} s`);

      // Started again and restarted in the air: kept, not running.
      t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.MISSION_START, 1, [0, 0]));
      await expect.poll(() => controller.acks(1, CMD.MISSION_START, t).map((a) => a.result), { timeout: 10_000, message: 'started again' }).toEqual([RESULT.ACCEPTED]);
      t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]));
      await expect.poll(() => controller.acks(1, CMD.COMPONENT_ARM_DISARM, t).map((a) => a.result), { timeout: 10_000, message: 'armed again' }).toEqual([RESULT.ACCEPTED]);
      await expect.poll(async () => (await hawk(server)).altitude as number, { timeout: 20_000, message: 'climbing again' }).toBeGreaterThan(5);
      ({ server } = await m0.restart());
      await expect.poll(async () => (await vehicles(server)).find((l) => l.name === 'ita-mission')?.vehicles.length, { timeout: 30_000, message: 'the link after the restart' }).toBe(1);
      const after = await hawk(server);
      note(testInfo, 'after the restart', JSON.stringify(after));
      expect(after, 'not running: on the ground, disarmed, not handed over').toMatchObject({ armed: false, onGround: true, handedOver: false, mission: { count: 7 } });
      expect(after.mode, 'not in Mission mode').not.toBe('Mission');
      const kept = await json(server, 'GET', `/api/plugins/mavlink/vehicles/${encodeURIComponent(id)}/mission`);
      expect(kept.items, 'the mission kept').toEqual(mission.items);
      const sinceRestart = Date.now();
      await sleep(4_000);
      expect(controller.heard(1, MSG.MISSION_ITEM_REACHED, sinceRestart), 'nothing reached after the restart').toEqual([]);
      expect((await hawk(server)).onGround, 'still on the ground').toBe(true);

      // The panel: the Mission column, and the overlay with its switch.
      const page = await m0.open();
      const panel = await vehiclesPanel(page);
      const row = panel.getByRole('listbox', { name: 'Vehicles of ita-mission' }).getByRole('option').filter({ hasText: 'Hawk' });
      await expect(row, 'the Mission column').toContainText(`Mission ${String((after.mission.current as number) + 1)} / 7`);
      const show = panel.page().getByRole('checkbox', { name: 'Show missions on the map' });
      await expect(show, 'on by default').toBeChecked();
      await page.evaluate(([lon, lat]) => (window as any).__itaProbe.mapView.goTo([lon, lat], 0.5), [(WP1.lon + WP2.lon + HOME.longitude) / 3, (WP1.lat + WP2.lat + HOME.latitude) / 3]);
      await expect.poll(() => lineColourPixels(page), { timeout: 15_000, message: 'the mission drawn' }).toBeGreaterThan(150);
      const on = await lineColourPixels(page);
      await show.uncheck();
      await expect.poll(() => lineColourPixels(page), { timeout: 10_000, message: 'the mission gone' }).toBeLessThan(on - 150);
      const off = await lineColourPixels(page);
      await show.check();
      await expect.poll(() => lineColourPixels(page), { timeout: 10_000, message: 'drawn again' }).toBeGreaterThan(off + 150);
      note(testInfo, 'overlay pixels', `on ${on}, off ${off}`);

      // Cleared: the column shows a dash.
      await controller.send(MSG.MISSION_CLEAR_ALL, missionTarget(1));
      await expect.poll(async () => (await hawk(server)).mission.count, { timeout: 10_000, message: 'cleared' }).toBe(0);
      await expect(row).toContainText('Mission –');
      await expect.poll(() => lineColourPixels(page), { timeout: 10_000, message: 'the cleared mission gone' }).toBeLessThan(on - 150);
    } finally {
      clearInterval(beat);
      await controller.close();
    }
  }, { probe: true });
});
