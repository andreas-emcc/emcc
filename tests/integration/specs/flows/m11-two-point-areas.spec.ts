// Quick run: @plugin-draw-tactical @plugin-symbology @plugin-map-view-2d
import { expect, test, type Page } from '@playwright/test';
import { watchRequests, type Request } from '../../lib/fields';
import { mapCentre, positionAt, userPause, withM0, type LonLat, type Point } from '../../lib/m0';

// M11 RC3 (MCA, 2026-12-11; owner ATG A): draw-tactical draws an area of at most two points as a line of its points
// (brief, function 2, criterion 20). Before, none of symbology's two-point area graphics could be placed: the map
// view's polygon needs three points, so the drawing vanished after the second click. Placed here through the Graphics
// panel as a user does: Occupy (AREA16: the centre, then a point on the circle) and Rectangular Target - Single Target
// (RECTANGULAR3: the middles of the two ends, AM its width, required). Each is stored as the catalogue says, a
// LineString of exactly the two points clicked.

test.describe.configure({ timeout: 180_000 });

type Case = { name: string; entity: string; am?: string };
const CASES: Case[] = [
  // APP-6D symbol set 25, Occupy: 341700.
  { name: 'Occupy', entity: '341700' },
  // APP-6D symbol set 25, Rectangular Target - Single Target: 240804 (RECTANGULAR3).
  { name: 'Rectangular Target - Single Target', entity: '240804', am: '300' },
];

/** About a pixel at the map's start: the clicked point and the stored one agree to within this many degrees. */
const CLOSE = 0.01;

function graphicsPanel(page: Page) {
  return page.getByRole('region', { name: 'Graphics', exact: true }).last();
}

/** Places the graphic named through the panel with two clicks and Enter; resolves with its create request. */
async function place(page: Page, sent: Request[], c: Case, a: Point, b: Point): Promise<Request> {
  const panel = graphicsPanel(page);
  await panel.getByRole('textbox', { name: 'Find a graphic', exact: true }).fill(c.name);
  await panel.getByRole('option', { name: c.name, exact: true }).first().click();
  const chosen = panel.getByRole('region', { name: 'The chosen graphic', exact: true });
  await expect(chosen.getByRole('heading', { name: c.name, exact: true }), 'the chosen graphic').toBeVisible();
  await expect(chosen, 'two points').toContainText('2 points');
  if (c.am !== undefined) {
    // A list amplifier is a group named after it, its entries "Distance 1", ... (draw-tactical's M12 lists)
    await chosen.getByRole('group', { name: /^AM Distances \(metres\)/ }).getByRole('textbox', { name: 'Distance 1', exact: true }).fill(c.am);
  }
  const placeButton = panel.getByRole('button', { name: 'Place graphic', exact: true }).first();
  await expect(placeButton, 'Place graphic enabled').toBeEnabled();
  await placeButton.click();
  await expect(panel.getByRole('button', { name: 'Stop placing', exact: true }).first(), 'the tool is on').toBeVisible();
  const from = sent.length;
  await page.mouse.click(a.x, a.y);
  await userPause(page);
  await page.mouse.click(b.x, b.y);
  await userPause(page);
  await page.keyboard.press('Enter');
  await expect.poll(() => sent.slice(from).filter((r) => r.operation === 'create').length, { message: `${c.name}: one create` }).toBe(1);
  return sent.slice(from).find((r) => r.operation === 'create')!;
}

function expectNear(actual: number[], expected: LonLat, what: string) {
  expect(Math.abs(actual[0] - expected[0]), `${what}: longitude ${actual[0]} vs ${expected[0]}`).toBeLessThan(CLOSE);
  expect(Math.abs(actual[1] - expected[1]), `${what}: latitude ${actual[1]} vs ${expected[1]}`).toBeLessThan(CLOSE);
}

test('two-point areas placed through the Graphics panel (M11 RC3, owner ATG A; draw-tactical function 2, criterion 20): Occupy, and Rectangular Target - Single Target with AM filled in, are each stored as a LineString of the two points clicked, with the graphic\'s code and AM', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ live, open }) => {
    let sent: Request[] = [];
    const page = await open((p) => {
      sent = watchRequests(p);
    });
    const centre = await mapCentre(page);
    for (const [i, c] of CASES.entries()) {
      // Left of the centre, clear of the right-hand panels; the second case lower down. The two points differ in x
      // and y, so that longitude and latitude cannot be swapped unseen.
      const a = { x: centre.x - 260, y: centre.y - 120 + i * 160 };
      const b = { x: centre.x - 120, y: centre.y - 60 + i * 160 };
      const at = [await positionAt(page, a), await positionAt(page, b)];
      const create = await place(page, sent, c, a, b);
      testInfo.annotations.push({ type: c.name, description: JSON.stringify(create) });
      expect(create.entityType, `${c.name}: an object`).toBe('object');
      const geometry = (create.data as { geometry: unknown }).geometry as { type: string; coordinates: number[][] };
      expect(geometry.type, `${c.name}: a LineString, not a Polygon`).toBe('LineString');
      expect(geometry.coordinates, `${c.name}: exactly the two points`).toHaveLength(2);
      expectNear(geometry.coordinates[0], at[0], `${c.name}, point 1`);
      expectNear(geometry.coordinates[1], at[1], `${c.name}, point 2`);
      await expect.poll(async () => (await live.getObjects([create.entityId])).found.length, { message: `${c.name}: stored` }).toBe(1);
      const object = (await live.getObjects([create.entityId])).found[0];
      testInfo.annotations.push({ type: `${c.name}, stored`, description: JSON.stringify(object) });
      console.log(`${c.name}, stored: ${JSON.stringify(object)}`);
      expect(object.geometry, `${c.name}: stored as sent`).toEqual(geometry);
      const sidc = object.symbol as { standard: string; sidc: string; modifiers?: { distances?: number[] } };
      expect(sidc.standard, `${c.name}: APP-6D`).toBe('APP-6D');
      expect(sidc.sidc.slice(4, 6), `${c.name}: symbol set 25`).toBe('25');
      expect(sidc.sidc.slice(10, 16), `${c.name}: entity ${c.entity}`).toBe(c.entity);
      expect(sidc.modifiers?.distances, `${c.name}: AM`).toEqual(c.am === undefined ? undefined : [Number(c.am)]);
      await page.keyboard.press('Escape');
      await userPause(page);
    }
  });
});
