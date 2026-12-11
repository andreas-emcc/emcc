// Quick run: @plugin-mavlink @plugin-simulator
import { mkdirSync, writeFileSync } from 'node:fs';
import { networkInterfaces } from 'node:os';
import { join } from 'node:path';
import { expect, test, type Page, type TestInfo } from '@playwright/test';
import { withM0 } from '../../lib/m0';
import { CMD, commandLong, heartbeat, MSG, newKeyHex, RESULT, signatureValid, startController, timestampOf } from '../../lib/mavlink.mjs';
import type { OwnServer } from '../../lib/own-server';
import { json, type State } from '../../lib/uav';
import { freePort, pluginState, portState, type Task } from '../../lib/udp-ports';

// MAVLink K4 (M11 T1; ADR-0069, the brief docs/plugins/briefs/mavlink.md, plugins/mavlink/README.md) with the ITA's
// own controller (lib/mavlink.mjs, from MAVLink's published frame format; no QGroundControl):
//   - a link off loopback without a signing key does not start, and one naming a key that is not there neither;
//   - a signed link: everything the vehicles send is signed with the key; a signed command is answered; unsigned,
//     wrongly signed, replayed and old frames are dropped and counted, with no answer;
//   - the link's highest classification: a vehicle labelled above it sends nothing and is not answered;
//   - GET vehicles;
//   - the Vehicles panel: Hand over lets the controller fly the vehicle, Take back denies it again.

test.describe.configure({ timeout: 240_000 });

const UNCLASSIFIED = { policy: 'NATO', classification: 'UNCLASSIFIED' };
const SECRET = { policy: 'NATO', classification: 'SECRET' };
const HOME = { longitude: 17.31, latitude: 62.39, height: 12 };

function vehicle(name: string, systemId: number, label = UNCLASSIFIED, home = HOME): State {
  return { name, systemId, kind: 'multirotor', label, home, camera: { on: false } };
}

async function mavlinkSettings(server: OwnServer, links: State[]): Promise<State[]> {
  await json(server, 'PUT', '/api/settings/plugins/mavlink', { links });
  return (await json(server, 'GET', '/api/settings/plugins/mavlink')).values.links as State[];
}

async function vehicles(server: OwnServer): Promise<State[]> {
  return (await json(server, 'GET', '/api/plugins/mavlink/vehicles')).links as State[];
}

async function linkOf(server: OwnServer, name: string): Promise<State | undefined> {
  return (await vehicles(server)).find((l) => l.name === name);
}

async function task(server: OwnServer, name: string): Promise<Task | undefined> {
  return (await pluginState(server, 'mavlink')).tasks.find((t) => t.name === name || t.name.endsWith(`/${name}`) || t.name.includes(name));
}

async function counter(server: OwnServer, link: string, name: string): Promise<number> {
  return (await task(server, link))?.counters[name] ?? 0;
}

/** An IPv4 address of this computer that is not loopback (for a link off loopback; never bound here). */
function lanAddress(): string | undefined {
  return Object.values(networkInterfaces()).flat().find((a) => a !== undefined && a.family === 'IPv4' && !a.internal)?.address;
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

test('MAVLink K4: a link off loopback needs a signing key; a signed link signs all it sends, answers a signed command and drops unsigned, wrongly signed, replayed and old frames; a vehicle above the link\'s highest classification sends nothing and is not answered; GET vehicles', async ({ browser }, testInfo) => {
  const key = Buffer.from(newKeyHex(), 'hex');
  await withM0(testInfo, browser, async (m0) => {
    // The key in the server's credentials folder, read at the start (server/README.md, keyedSha256).
    const credentials = join(m0.server.emccFolder, 'settings', 'credentials');
    mkdirSync(credentials, { recursive: true });
    writeFileSync(join(credentials, 'key-ita.properties'), `emc2.keys.ita.secret=${key.toString('hex')}\n`);
    const { server } = await m0.restart();

    const linkPort = await freePort();
    const controller = await startController({ linkPort, key, linkId: 7 });
    const beat = setInterval(() => void controller.send(MSG.HEARTBEAT, heartbeat()), 1_000);
    try {
      const lan = lanAddress();
      const lanPort = await freePort([linkPort]);
      const links: State[] = [
        {
          name: 'ita-gcs', transport: 'udp', listen: { address: '127.0.0.1', port: linkPort }, host: '127.0.0.1', port: controller.port,
          signingKey: 'ita', signingLinkId: 3, highestClassification: { policy: 'NATO', classification: 'CONFIDENTIAL' },
          vehicles: [vehicle('Hawk', 1), vehicle('Raven', 2, SECRET, { longitude: 17.33, latitude: 62.41, height: 12 })],
        },
        { name: 'ita-nokey', transport: 'udp', listen: { address: '127.0.0.1', port: await freePort([linkPort, lanPort]) }, host: '127.0.0.1', port: 9, signingKey: 'missing', vehicles: [vehicle('Kite', 5)] },
      ];
      if (lan !== undefined) links.push({ name: 'ita-lan', transport: 'udp', listen: { address: lan, port: lanPort }, host: lan, port: 9, vehicles: [vehicle('Owl', 6)] });
      else testInfo.annotations.push({ type: 'note', description: 'no IPv4 address off loopback: the off-loopback link is not tried' });
      await mavlinkSettings(server, links);

      // The links that must not start.
      if (lan !== undefined) {
        await expect.poll(async () => (await linkOf(server, 'ita-lan'))?.state, { timeout: 20_000, message: 'off loopback without a key' }).toMatch(/Signing key required/);
        expect((await linkOf(server, 'ita-lan'))?.vehicles, 'no vehicles on a link that does not run').toEqual([]);
        expect((await portState(server, lanPort)).emcc, 'no socket off loopback').toEqual([]);
      }
      await expect.poll(async () => (await linkOf(server, 'ita-nokey'))?.state, { timeout: 20_000, message: 'a key that is not there' }).toMatch(/Signing key not usable \(signingKey\)/);

      // The signed link: heard, and everything the vehicles send is signed with the key.
      await expect.poll(async () => (await linkOf(server, 'ita-gcs'))?.heard, { timeout: 30_000, message: 'the controller heard' }).toBe(true);
      await expect.poll(() => controller.heard(1, MSG.HEARTBEAT).length, { timeout: 20_000, message: 'Hawk\'s heartbeats' }).toBeGreaterThan(2);
      await sleep(3_000);
      const fromLink = controller.received.filter((f) => f.sysid === 1);
      expect(fromLink.length, 'frames from Hawk').toBeGreaterThan(5);
      expect(fromLink.filter((f) => !f.signed).length, 'unsigned frames from the link').toBe(0);
      expect(fromLink.filter((f) => !signatureValid(f, key)).length, 'frames not signed with the key').toBe(0);
      expect(new Set(fromLink.map((f) => f.linkId)), 'the link\'s signing link id').toEqual(new Set([3]));
      const stamps = fromLink.map((f) => f.timestamp as number);
      expect(stamps.every((t, i) => i === 0 || t > stamps[i - 1]), 'timestamps never go back').toBe(true);
      expect(Math.abs(Number(timestampOf()) - stamps.at(-1)!) / 100_000, 'timestamps near the clock (s)').toBeLessThan(10);

      // Above the highest classification: Raven sends nothing.
      expect(controller.received.filter((f) => f.sysid === 2).length, 'frames from Raven (SECRET above CONFIDENTIAL)').toBe(0);

      // A signed command is answered (DENIED: Hawk is not handed over).
      const t0 = Date.now();
      const signedArm = controller.frameOf(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]));
      await controller.sendRaw(signedArm);
      await expect.poll(() => controller.acks(1, CMD.COMPONENT_ARM_DISARM, t0).map((a) => a.result), { timeout: 10_000, message: 'a signed command answered' }).toEqual([RESULT.DENIED]);

      // Dropped and counted, with no answer.
      const before = {
        unsigned: await counter(server, 'ita-gcs', 'dropped: unsigned'),
        bad: await counter(server, 'ita-gcs', 'dropped: bad signature'),
        old: await counter(server, 'ita-gcs', 'dropped: old timestamp'),
        above: await counter(server, 'ita-gcs', 'dropped: above classification'),
      };
      const t1 = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]), { sign: false });
      await expect.poll(() => counter(server, 'ita-gcs', 'dropped: unsigned'), { timeout: 10_000, message: 'unsigned dropped' }).toBe(before.unsigned + 1);
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]), { corrupt: true });
      await expect.poll(() => counter(server, 'ita-gcs', 'dropped: bad signature'), { timeout: 10_000, message: 'a wrong signature dropped' }).toBe(before.bad + 1);
      await controller.sendRaw(signedArm);
      await expect.poll(() => counter(server, 'ita-gcs', 'dropped: old timestamp'), { timeout: 10_000, message: 'a replayed frame dropped' }).toBe(before.old + 1);
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]), { timestamp: timestampOf(Date.now() - 120_000) });
      await expect.poll(() => counter(server, 'ita-gcs', 'dropped: old timestamp'), { timeout: 10_000, message: 'a frame two minutes old dropped' }).toBe(before.old + 2);
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 2, [1]));
      await expect.poll(() => counter(server, 'ita-gcs', 'dropped: above classification'), { timeout: 10_000, message: 'a command for Raven dropped' }).toBeGreaterThan(before.above);
      await sleep(2_000);
      expect(controller.acks(1, CMD.COMPONENT_ARM_DISARM, t1), 'no answer to a dropped frame').toEqual([]);
      expect(controller.acks(2, CMD.COMPONENT_ARM_DISARM, t1), 'no answer for Raven').toEqual([]);
      const counters = (await task(server, 'ita-gcs'))!.counters;
      testInfo.annotations.push({ type: 'the link\'s counters', description: JSON.stringify(counters) });

      // GET vehicles.
      const link = (await linkOf(server, 'ita-gcs'))!;
      testInfo.annotations.push({ type: 'GET vehicles', description: JSON.stringify(link) });
      expect(link).toMatchObject({ name: 'ita-gcs', degraded: false, heard: true, signed: true });
      expect(link.vehicles.map((v: State) => v.name).sort(), 'both vehicles, Raven made and moved though not offered').toEqual(['Hawk', 'Raven']);
      const hawk = link.vehicles.find((v: State) => v.name === 'Hawk');
      expect(hawk).toMatchObject({ systemId: 1, kind: 'multirotor', handedOver: false, armed: false, onGround: true, mission: { count: 0 } });
      expect(typeof hawk.id).toBe('string');
      expect(typeof hawk.object).toBe('string');
    } finally {
      clearInterval(beat);
      await controller.close();
    }
  });
});

/**
 * Polls GET vehicles until Hawk's handedOver is `value`, and records how long that took: the answer can lag the
 * hand-over's 200 (seen 2026-12-08), while the vehicle already obeys it.
 */
async function handedOverIs(server: OwnServer, value: boolean, testInfo: TestInfo, what: string): Promise<void> {
  const at = Date.now();
  await expect.poll(async () => (await linkOf(server, 'ita-panel'))!.vehicles[0].handedOver, { timeout: 15_000, intervals: [100], message: `GET vehicles after ${what}` }).toBe(value);
  const lag = `handedOver ${String(value)} after ${Date.now() - at} ms`;
  testInfo.annotations.push({ type: `GET vehicles after ${what}`, description: lag });
  console.log(`m11-mavlink: GET vehicles after ${what}: ${lag}`);
}

async function vehiclesPanel(page: Page) {
  const tab = page.getByRole('tablist', { name: 'Views' }).getByRole('tab', { name: 'Simulation', exact: true });
  await tab.click();
  await expect(tab).toHaveAttribute('aria-selected', 'true');
  const toggle = page.locator('section.panel > header .panel-toggle', { hasText: 'Vehicles' }).filter({ visible: true }).first();
  await expect(toggle).toBeVisible();
  if ((await toggle.getAttribute('aria-expanded')) === 'false') await toggle.click();
  return page.getByRole('region', { name: 'Link ita-panel' });
}

test('MAVLink K4: the Vehicles panel hands a vehicle over, so the controller arms it and takes off, and takes it back, so its commands are denied again', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, open }) => {
    const linkPort = await freePort();
    const controller = await startController({ linkPort });
    const beat = setInterval(() => void controller.send(MSG.HEARTBEAT, heartbeat()), 1_000);
    try {
      await mavlinkSettings(server, [{ name: 'ita-panel', transport: 'udp', listen: { address: '127.0.0.1', port: linkPort }, host: '127.0.0.1', port: controller.port, vehicles: [vehicle('Hawk', 1)] }]);
      await expect.poll(async () => (await linkOf(server, 'ita-panel'))?.heard, { timeout: 30_000, message: 'the controller heard' }).toBe(true);
      const page = await open();
      const panel = await vehiclesPanel(page);
      // The link's line: its state, then Unsigned (pca-mavlink/k4-findings; "Controller heard ·" is gone).
      await expect(panel.locator('header'), 'the link\'s line').toContainText('Unsigned');
      await expect(panel.locator('header')).not.toContainText('Controller heard ·');
      const row = panel.getByRole('listbox', { name: 'Vehicles of ita-panel' }).getByRole('option').filter({ hasText: 'Hawk' });
      await expect(row).toContainText('Multirotor, system 1');
      await expect(row).toContainText('Not handed over');
      await expect(row).toContainText('On the ground');

      // Not handed over: denied.
      let t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]));
      await expect.poll(() => controller.acks(1, CMD.COMPONENT_ARM_DISARM, t).map((a) => a.result), { timeout: 10_000, message: 'denied before the hand-over' }).toEqual([RESULT.DENIED]);

      // Handed over: armed and taking off.
      await page.getByRole('button', { name: 'Hand over Hawk', exact: true }).click();
      await expect(row).toContainText('Handed over');
      await handedOverIs(server, true, testInfo, 'Hand over');
      t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.COMPONENT_ARM_DISARM, 1, [1]));
      await expect.poll(() => controller.acks(1, CMD.COMPONENT_ARM_DISARM, t).map((a) => a.result), { timeout: 10_000, message: 'armed once handed over' }).toEqual([RESULT.ACCEPTED]);
      await expect(row).toContainText('Armed', { timeout: 10_000 });
      t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.NAV_TAKEOFF, 1, [0, 0, 0, Number.NaN, Number.NaN, Number.NaN, 30]));
      await expect.poll(() => controller.acks(1, CMD.NAV_TAKEOFF, t).map((a) => a.result), { timeout: 10_000, message: 'take-off accepted' }).toEqual([RESULT.ACCEPTED]);
      await expect.poll(async () => (await linkOf(server, 'ita-panel'))!.vehicles[0].altitude as number, { timeout: 30_000, message: 'climbing' }).toBeGreaterThan(5);
      await expect(row).toContainText(/\d+ m above home/, { timeout: 10_000 });

      // Taken back: denied again, and it holds where it is.
      await page.getByRole('button', { name: 'Take back Hawk', exact: true }).click();
      await expect(row).toContainText('Not handed over');
      t = Date.now();
      await controller.send(MSG.COMMAND_LONG, commandLong(CMD.NAV_TAKEOFF, 1, [0, 0, 0, Number.NaN, Number.NaN, Number.NaN, 60]));
      await expect.poll(() => controller.acks(1, CMD.NAV_TAKEOFF, t).map((a) => a.result), { timeout: 10_000, message: 'denied after Take back' }).toEqual([RESULT.DENIED]);
      await handedOverIs(server, false, testInfo, 'Take back');
      const after = (await linkOf(server, 'ita-panel'))!.vehicles[0];
      expect(after, 'it holds where it is').toMatchObject({ handedOver: false, onGround: false });
    } finally {
      clearInterval(beat);
      await controller.close();
    }
  });
});
