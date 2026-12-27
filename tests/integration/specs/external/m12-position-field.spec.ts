// Quick run: @plugin-mavlink @plugin-coordinates @plugin-terrain @plugin-map-view-2d @settings
// Quick run of this file alone (needs the ESA's Sundsvall DTED):
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'   (or EMC2_TERRAIN_DTED = '<a DTED folder>')
//   node tests/integration/run.mjs --skip-build -- specs/external/m12-position-field.spec.ts
import { existsSync } from 'node:fs';
import { expect, test, type Locator, type Page } from '@playwright/test';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { createSymbol, seededLayer } from '../../lib/live.mjs';
import { mapCentre, openApp, positionAt, withM0, type LonLat } from '../../lib/m0';
import { stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import { assembledPlugins, installPlugins } from '../../lib/plugins.mjs';
import { json, terrainGround, type State } from '../../lib/uav';

// M12 C5 live (ADR-0075 points 2 to 4; the CDA's cda/history-c5-position-field, owner AVV A): the settings form's
// position field, in mavlink's vehicle "Home" (the object shape with a height, in a list item nested in a link's item).
// 1. With terrain on the ESA's Sundsvall DTED and the coordinates plugin (the user's format DD):
//    - MGRS, DMS and UTM typed into the box are read (Enter, and leaving the box); the stored line under it is the
//      position the ITA's own conversion gives (UTM by Krüger's series, MGRS from it; DMS by hand), and the box shows it
//      back in DD; each time the height is the terrain's there (GET /heights), "Height from the terrain" on;
//    - unreadable text marks the field, the stored value stays, and Save is off;
//    - "Map centre" takes the View map's centre, "Selected object" the one selected symbol's point;
//    - "Pick on map": the map with the bar naming the field while the Settings tab stays chosen; a click at the map's
//      centre comes back as that position, Settings as it was (the vehicle's form open, its unsaved name kept), the focus
//      on the button; Esc ends a second pick with nothing taken;
//    - a typed height turns "Height from the terrain" off; saved, the server holds the position and the typed height.
// 2. Without the terrain plugin: the check box is off and disabled, the field says there are no terrain heights, a
//    typed MGRS gives the position with the height as it was, and a typed height is saved.
// Not here: a selected object that is not a point (A2, the CDA's geometryCentre tests); the field's look (the UXA's).

test.describe.configure({ timeout: 300_000 });

const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const LINK = 'ita-position';
const VEHICLE = 'Eagle 1';
/** The vehicle's home before the test (latitude ≠ longitude, ADR-0007), in the DTED's east cell. */
const HOME0 = { longitude: 17.31, latitude: 62.39, height: 12 };
/** The three typed positions, all on the DTED's cell e017 n62. */
const BY_MGRS: LonLat = [17.2875, 62.3612];
const BY_DMS: LonLat = [17.325, 62.375]; // 62°22'30.0" N 017°19'30.0" E
const DMS_TEXT = `62°22'30.0" N 017°19'30.0" E`;
const BY_UTM: LonLat = [17.3421, 62.4103];
/** The View map's centre for "Map centre" and the symbol for "Selected object"; the pick clicks off the centre. */
const CENTRE: LonLat = [17.2766, 62.4012];
const SYMBOL: LonLat = [17.3555, 62.3488];
/** The pick's pixel against the map's centre (at 20 m per pixel about 2.4 km east and 1.6 km north). */
const PICK_OFFSET = { x: 120, y: -80 };

// ---------- The ITA's own UTM and MGRS (WGS84; Krüger's series to n³, millimetres in a zone) ----------

const A_WGS = 6378137;
const F_WGS = 1 / 298.257223563;

function utm([lon, lat]: LonLat): { zone: number; band: string; easting: number; northing: number } {
  const zone = Math.floor((lon + 180) / 6) + 1;
  const n = F_WGS / (2 - F_WGS);
  const A = (A_WGS / (1 + n)) * (1 + n ** 2 / 4 + n ** 4 / 64);
  const alpha = [n / 2 - (2 * n ** 2) / 3 + (5 * n ** 3) / 16, (13 * n ** 2) / 48 - (3 * n ** 3) / 5, (61 * n ** 3) / 240];
  const phi = (lat * Math.PI) / 180;
  const lambda = ((lon - (zone * 6 - 183)) * Math.PI) / 180;
  const c = (2 * Math.sqrt(n)) / (1 + n);
  const t = Math.sinh(Math.atanh(Math.sin(phi)) - c * Math.atanh(c * Math.sin(phi)));
  const xi = Math.atan(t / Math.cos(lambda));
  const eta = Math.atanh(Math.sin(lambda) / Math.sqrt(1 + t * t));
  let e = eta;
  let nn = xi;
  alpha.forEach((a, i) => {
    const j = 2 * (i + 1);
    e += a * Math.cos(j * xi) * Math.sinh(j * eta);
    nn += a * Math.sin(j * xi) * Math.cosh(j * eta);
  });
  const band = 'CDEFGHJKLMNPQRSTUVWX'[Math.floor((lat + 80) / 8)]!;
  return { zone, band, easting: 500000 + 0.9996 * A * e, northing: 0.9996 * A * nn };
}

function utmText(p: LonLat): string {
  const u = utm(p);
  return `${u.zone}${u.band} ${Math.round(u.easting)} ${Math.round(u.northing)}`;
}

/** MGRS to the metre: the 100 km square's letters by the AA scheme (zones 1 to 60, sets 1 to 6). */
function mgrsText(p: LonLat): string {
  const u = utm(p);
  const set = ((u.zone - 1) % 3);
  const columns = ['ABCDEFGH', 'JKLMNPQR', 'STUVWXYZ'][set]!;
  const rows = 'ABCDEFGHJKLMNPQRSTUV';
  const column = columns[Math.floor(u.easting / 100000) - 1]!;
  const row = rows[(Math.floor(u.northing / 100000) + (u.zone % 2 === 0 ? 5 : 0)) % 20]!;
  const pad = (x: number) => String(Math.floor(x) % 100000).padStart(5, '0');
  return `${u.zone}${u.band}${column}${row} ${pad(u.easting)} ${pad(u.northing)}`;
}

// ---------- The page ----------

type ProbeView = { goTo(c: LonLat, r: number): void; viewport: { center: number[]; resolution: number }; selection: { value: readonly string[]; set(ids: string[]): void } };

function views(page: Page): Locator {
  return page.getByRole('tablist', { name: 'Views' });
}

async function switchTo(page: Page, name: 'View' | 'Settings'): Promise<void> {
  await views(page).getByRole('tab', { name, exact: true }).click();
  await expect(views(page).getByRole('tab', { name, exact: true })).toHaveAttribute('aria-selected', 'true');
}

async function goTo(page: Page, center: LonLat, resolution: number): Promise<void> {
  await page.evaluate(([c, r]) => (window as unknown as { __itaProbe: { mapView: ProbeView } }).__itaProbe.mapView.goTo(c, r), [center, resolution] as const);
  await expect.poll(() => page.evaluate(() => (window as unknown as { __itaProbe: { mapView: ProbeView } }).__itaProbe.mapView.viewport.center), { message: `the map at ${String(center)}` })
    .toEqual([expect.closeTo(center[0], 6), expect.closeTo(center[1], 6)]);
}

/**
 * Opens Settings, MAVLink and the link; resolves with the link's form (the vehicles are an inline list in it, the
 * vehicle's entry open).
 */
async function linkForm(page: Page): Promise<Locator> {
  await switchTo(page, 'Settings');
  await page.getByRole('tablist', { name: 'Settings', exact: true }).getByRole('tab', { name: 'MAVLink', exact: true }).click();
  const links = page.getByRole('region', { name: 'Links' });
  await links.getByRole('button', { name: LINK, exact: true }).click();
  const form = links.getByRole('complementary', { name: LINK });
  await expect(form.getByRole('textbox', { name: 'Home', exact: true })).toBeVisible({ timeout: 15_000 });
  return form;
}

function home(form: Locator) {
  const group = form.getByRole('group', { name: 'Home', exact: true });
  return {
    group,
    box: group.getByRole('textbox', { name: 'Home', exact: true }),
    height: group.getByRole('textbox', { name: 'Height', exact: true }),
    terrain: group.getByRole('checkbox', { name: 'Height from the terrain' }),
    map: (name: 'Map centre' | 'Selected object' | 'Pick on map') => group.getByRole('button', { name, exact: true }),
  };
}

/** The stored line under the box: "Longitude 17.310000°, latitude 62.390000° (WGS84)". */
async function storedPosition(group: Locator): Promise<LonLat | null> {
  const text = (await group.locator('p.field-help').first().textContent()) ?? '';
  const m = /^Longitude (-?[\d.]+)°, latitude (-?[\d.]+)°/.exec(text);
  return m === null ? null : [Number(m[1]), Number(m[2])];
}

async function expectStored(group: Locator, expected: LonLat, degrees: number, what: string): Promise<void> {
  await expect.poll(async () => {
    const p = await storedPosition(group);
    return p !== null && Math.abs(p[0] - expected[0]) <= degrees && Math.abs(p[1] - expected[1]) <= degrees;
  }, { message: `${what}: the stored line near ${String(expected)}` }).toBe(true);
}

/** terrain's heights at the points, in one request (one lookup per user at a time). */
async function terrainHeights(server: OwnServer, points: LonLat[]): Promise<number[]> {
  const answer = await json(server, 'GET', `/api/plugins/terrain/heights?at=${points.map(([lon, lat]) => `${lon},${lat}`).join(';')}`);
  expect(answer.heights, `terrain's heights at ${JSON.stringify(points)}`).toEqual(points.map(() => expect.any(Number)));
  return answer.heights;
}

async function expectHeight(height: Locator, metres: number, what: string): Promise<void> {
  await expect.poll(async () => Number(await height.inputValue()), { message: `${what}: the height` }).toBeCloseTo(metres, 1);
}

/** The link, off (no socket), with one vehicle at HOME0; through the settings API. */
async function seedLink(server: OwnServer): Promise<void> {
  await json(server, 'PUT', '/api/settings/plugins/mavlink', {
    links: [{
      name: LINK, enabled: false, transport: 'udp', listen: { address: '127.0.0.1', port: 47099 },
      vehicles: [{ name: VEHICLE, systemId: 7, kind: 'multirotor', home: HOME0, camera: { on: false } }],
    }],
  });
}

async function savedHome(server: OwnServer): Promise<State> {
  const links = (await json(server, 'GET', '/api/settings/plugins/mavlink')).values.links as State[];
  return links.find((l) => l.name === LINK)!.vehicles[0].home;
}

const note = (what: string) => console.log(`[m12-position-field] ${what}`);

// ---------- 1. With terrain ----------

test('M12 C5: the position field in mavlink\'s vehicle Home — MGRS, DMS and UTM read, Map centre, Selected object and Pick on map, the height from the Sundsvall DTED, a typed height', async ({ browser }, testInfo) => {
  test.skip(!existsSync(DTED), externalMissing('the Sundsvall DTED', DTED));
  await withM0(testInfo, browser, async ({ server, live, snapshot, open }) => {
    await terrainGround(server, DTED);
    await seedLink(server);
    const symbol = createSymbol(seededLayer(snapshot), 0, { name: 'ITA home here' }) as any;
    symbol.data.geometry.coordinates = SYMBOL;
    expect(await live.change(symbol), 'the symbol').toMatchObject({ outcome: 'applied' });
    const [hDms, hSymbol] = await terrainHeights(server, [BY_DMS, SYMBOL]);
    /** terrain's height at the position the field stored. */
    const terrainHere = async () => (await terrainHeights(server, [(await storedPosition(h.group))!]))[0]!;

    const page = await open(undefined, undefined); // DD as the user's format; the View's map is shown
    await goTo(page, CENTRE, 20);
    await page.evaluate((id) => (window as unknown as { __itaProbe: { mapView: ProbeView } }).__itaProbe.mapView.selection.set([id]), symbol.entityId as string);

    const form = await linkForm(page);
    const h = home(form);
    await expectStored(h.group, [HOME0.longitude, HOME0.latitude], 1e-6, 'at the start');
    await expect(h.height).toHaveValue('12');
    await expect(h.terrain, 'on at the opening where terrain is (A4)').toBeChecked();
    await expect(h.group, 'the coordinates plugin reads the formats').toContainText('Any format the coordinates plugin reads');
    const save = form.getByRole('button', { name: 'Save link', exact: true });

    // MGRS, read on Enter
    const mgrs = mgrsText(BY_MGRS);
    await h.box.fill(mgrs);
    await h.box.press('Enter');
    await expectStored(h.group, BY_MGRS, 2e-5, `MGRS ${mgrs}`);
    const hMgrs = await terrainHere();
    await expectHeight(h.height, hMgrs, 'MGRS');
    await expect(h.box, 'shown back in the user\'s DD').toHaveValue(/^62\.361\d+° N 17\.287\d+° E$/);
    note(`MGRS ${mgrs}: box "${await h.box.inputValue()}", height ${await h.height.inputValue()} (terrain ${hMgrs})`);

    // DMS, read when the box is left
    await h.box.fill(DMS_TEXT);
    await h.height.focus();
    await expectStored(h.group, BY_DMS, 1e-6, `DMS ${DMS_TEXT}`);
    await expectHeight(h.height, hDms!, 'DMS');
    note(`DMS ${DMS_TEXT}: box "${await h.box.inputValue()}", height ${await h.height.inputValue()} (terrain ${hDms})`);

    // UTM
    const utmT = utmText(BY_UTM);
    await h.box.fill(utmT);
    await h.box.press('Enter');
    await expectStored(h.group, BY_UTM, 2e-5, `UTM ${utmT}`);
    const hUtm = await terrainHere();
    await expectHeight(h.height, hUtm, 'UTM');
    note(`UTM ${utmT}: box "${await h.box.inputValue()}", height ${await h.height.inputValue()} (terrain ${hUtm})`);

    // Unreadable text: the field is marked, the value stays, Save is off
    await h.box.fill('33VXX 99999 99999');
    await h.box.press('Enter');
    await expect(h.box).toHaveAttribute('aria-invalid', 'true');
    await expect(save, 'Save off while the text cannot be read').toBeDisabled();
    await expectStored(h.group, BY_UTM, 2e-5, 'after unreadable text');
    note(`unreadable MGRS: "${(await h.group.textContent())?.match(/[^.]*square[^.]*\./i)?.[0] ?? (await h.group.textContent())}"`);
    await h.box.fill(utmT);
    await h.box.press('Enter');
    await expect(h.box).not.toHaveAttribute('aria-invalid', 'true');

    // Map centre and Selected object
    await h.map('Map centre').click();
    await expectStored(h.group, CENTRE, 1e-6, 'Map centre');
    await h.map('Selected object').click();
    await expectStored(h.group, SYMBOL, 1e-6, 'Selected object');
    await expectHeight(h.height, hSymbol!, 'Selected object');

    // Pick on map: an unsaved name in the vehicle comes back with the form
    const name = form.getByRole('group', { name: /^Vehicle 1: / }).getByRole('textbox', { name: 'Name', exact: true });
    await name.fill('Eagle 1b');
    await h.map('Pick on map').click();
    // The bar is the SDK's Notice, a status, with the text and Cancel (one status since the CDA's d038fac72)
    const bar = page.getByRole('status').filter({ hasText: 'Click the position for Home. Esc cancels.' });
    await expect(bar).toBeVisible();
    await expect(views(page).getByRole('tab', { name: 'Settings', exact: true }), 'Settings stays chosen while picking').toHaveAttribute('aria-selected', 'true');
    const centre = await mapCentre(page);
    const point = { x: centre.x + PICK_OFFSET.x, y: centre.y + PICK_OFFSET.y };
    const there = await positionAt(page, point); // the cursor display's DD at the pixel
    await page.mouse.click(point.x, point.y);
    await expect(bar).toBeHidden();
    await expect(h.map('Pick on map'), 'the focus back on the button').toBeFocused();
    await expect(name, 'the unsaved name after the pick').toHaveValue('Eagle 1b');
    await expectStored(h.group, there, 2e-6, 'Pick on map');
    const picked = (await storedPosition(h.group))!;
    const hPick = await terrainHere();
    await expectHeight(h.height, hPick, 'Pick on map');
    note(`picked ${String(picked)}, the cursor display ${String(there)}, height ${await h.height.inputValue()} (terrain ${hPick})`);

    // A second pick ended with Esc takes nothing
    await h.map('Pick on map').click();
    await expect(bar).toBeVisible();
    await page.keyboard.press('Escape');
    await expect(bar).toBeHidden();
    await expect(h.map('Pick on map')).toBeFocused();
    await expectStored(h.group, picked, 1e-6, 'after Esc');

    // A typed height turns the terrain's off; saved
    await h.height.fill('412');
    await expect(h.terrain, 'a typed height turns it off').not.toBeChecked();
    await expect(save).toBeEnabled();
    await save.click();
    await expect.poll(async () => savedHome(server), { message: 'the saved home' })
      .toEqual({ longitude: expect.closeTo(picked[0], 6), latitude: expect.closeTo(picked[1], 6), height: 412 });
    note(`saved ${JSON.stringify(await savedHome(server))}`);
  }, { probe: true });
});

// ---------- 2. Without the terrain plugin ----------

test('M12 C5: without the terrain plugin the position field says so, its check box is off, a typed MGRS keeps the height and a typed height is saved', async ({ browser }, testInfo) => {
  await withOwnServers(testInfo, async (folders, start) => {
    installPlugins(folders.pluginsDir, { only: assembledPlugins().filter((id) => id !== 'terrain') });
    const server = await start();
    try {
      await seedLink(server);
      const context = await browser.newContext({ baseURL: server.baseUrl, serviceWorkers: 'block' });
      const errors: string[] = [];
      try {
        const page = await context.newPage();
        page.on('console', (m) => { if (m.type() === 'error') errors.push(m.text()); });
        page.on('pageerror', (e) => errors.push(e.message));
        await openApp(page);
        const form = await linkForm(page);
        const h = home(form);
        await expect(h.terrain).not.toBeChecked();
        await expect(h.terrain).toBeDisabled();
        await expect(h.group).toContainText('No terrain heights here (the terrain plugin is not here): type the height.');
        const mgrs = mgrsText(BY_MGRS);
        await h.box.fill(mgrs);
        await h.box.press('Enter');
        await expectStored(h.group, BY_MGRS, 2e-5, `MGRS ${mgrs} without terrain`);
        await expect(h.height, 'the height kept').toHaveValue('12');
        await h.height.fill('250.5');
        await form.getByRole('button', { name: 'Save link', exact: true }).click();
        await expect.poll(async () => savedHome(server), { message: 'the saved home' })
          .toEqual({ longitude: expect.closeTo(BY_MGRS[0], 4), latitude: expect.closeTo(BY_MGRS[1], 4), height: 250.5 });
        note(`without terrain, saved ${JSON.stringify(await savedHome(server))}`);
      } finally {
        await context.close();
      }
      expect(errors, 'browser console errors').toEqual([]);
    } finally {
      await stopOwnServer(server);
    }
  });
});
