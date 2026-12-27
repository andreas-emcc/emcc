// Quick run: @plugin-gmti @settings
// Quick run of this file alone: node tests/integration/run.mjs --skip-build -- specs/flows/cr-0065-fades.spec.ts
import { expect, test, type Locator, type Page } from '@playwright/test';
import { withM0 } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';

// CR-0065 in a running server (MCA, 2026-12-12; data model and SDK 1.14.0). gmti is the only plugin with stepped fades
// (`fadeSetting`): detectionFade and dwellAreaFade.
// - Part 1: "Use the default" on a fade in Settings › GMTI stores no value. The settings the plugin and the browsers
//   get (GET /api/plugins' settings) carry the schema's default, so the fade is on with its defaults. The stored values
//   (GET /api/settings/plugins/gmti) stay without it. Point 3: the form keeps saying "the plugin's default" (the ITA's
//   finding of 2026-12-12, fixed by the CDA's stored settings form, cda/cr-0065-stored-form).
// - Part 2: a fade turned off in the form is stored as {"on": false}: its three hidden fields are not kept (C5), and
//   none is filled in for the plugin and the browsers either (a hidden field gets no default).

const SETTINGS = '/api/settings/plugins/gmti';
const FADES = {
  detectionFade: { label: 'Detection fade', default: { on: true, fromSeconds: 10, stepPercent: 5, invisibleAtSeconds: 100 } },
  dwellAreaFade: { label: 'Dwell area fade', default: { on: true, fromSeconds: 5, stepPercent: 5, invisibleAtSeconds: 15 } },
} as const;
type Fade = keyof typeof FADES;
const NAMES = Object.keys(FADES) as Fade[];
/** A fade unlike the default, so that the form shows its fields and "Use the default". */
const SET = { on: true, fromSeconds: 20, stepPercent: 10, invisibleAtSeconds: 200 };

async function json(server: OwnServer, method: string, path: string, body?: unknown): Promise<any> {
  const response = await fetch(`${server.baseUrl}${path}`, {
    method, headers: body === undefined ? {} : { 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  expect(response.status, `${method} ${path}: ${text}`).toBe(200);
  return text === '' ? null : JSON.parse(text);
}

/** What is stored (and what the form shows). */
async function stored(server: OwnServer): Promise<Record<string, unknown>> {
  return (await json(server, 'GET', SETTINGS)).values;
}

/** What the plugin and the browsers get (CR-0065 part 1: GET /api/plugins' settings). */
async function given(server: OwnServer): Promise<Record<string, unknown>> {
  const plugins = await json(server, 'GET', '/api/plugins');
  const gmti = (Array.isArray(plugins) ? plugins : plugins.plugins).find((p: any) => p.id === 'gmti');
  expect(gmti, 'gmti in /api/plugins').toBeDefined();
  return gmti.settings;
}

/** Both fades set unlike their defaults, through the API (what the form saves), the rest as stored. */
async function setFades(server: OwnServer): Promise<void> {
  const values = await stored(server);
  await json(server, 'PUT', SETTINGS, { ...values, detectionFade: SET, dwellAreaFade: SET });
  for (const name of NAMES) expect((await stored(server))[name], `${name} set`).toEqual(SET);
}

/** Settings › GMTI, its folded groups opened. */
async function openGmti(page: Page): Promise<Locator> {
  await page.goto('/#settings/plugin/gmti');
  const entry = page.getByRole('tabpanel', { name: /^GMTI/ });
  await expect(entry.getByRole('heading', { name: 'GMTI', level: 2 })).toBeVisible({ timeout: 30_000 });
  const folded = entry.locator('details:not([open]) > summary');
  for (let n = await folded.count(); n > 0; n = await folded.count()) await folded.first().click();
  return entry;
}

function fade(entry: Locator, name: Fade): Locator {
  return entry.getByRole('group', { name: FADES[name].label, exact: true });
}

async function save(entry: Locator): Promise<void> {
  await entry.getByRole('button', { name: 'Save', exact: true }).click();
  await expect(entry.getByRole('status').filter({ hasText: 'Saved.' })).toBeVisible();
}

test('CR-0065 part 1: "Use the default" on gmti\'s fades in Settings › GMTI stores no value, and the plugin and the browsers get each fade on with its schema default; the form says "the plugin\'s default"', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, open }) => {
    await setFades(server);
    const page = await open();
    const entry = await openGmti(page);
    for (const name of NAMES) {
      await fade(entry, name).getByRole('button', { name: `Use the default for ${FADES[name].label}`, exact: true }).click();
    }
    await save(entry);

    const values = await stored(server);
    const settings = await given(server);
    testInfo.annotations.push({ type: 'stored', description: JSON.stringify(Object.fromEntries(NAMES.map((n) => [n, values[n] ?? null]))) });
    testInfo.annotations.push({ type: 'given', description: JSON.stringify(Object.fromEntries(NAMES.map((n) => [n, settings[n] ?? null]))) });
    for (const name of NAMES) {
      expect(values[name], `${name}: stored without a value`).toBeUndefined();
      expect(settings[name], `${name}: the plugin and the browsers get the fade on with its defaults`).toEqual(FADES[name].default);
    }
  });
});

test('CR-0065 part 1 point 3: after "Use the default" the form, opened again, still says "the plugin\'s default" for each fade, and saving another setting stores no copy of the fades\' defaults', async ({ browser }, testInfo) => {
  // The ITA's finding of 2026-12-12 (the form showed the filled defaults from the settings messages, and a save stored
  // them), fixed by the CDA's stored settings form; seen passing in T7's full run on Linux, 2026-12-21.
  await withM0(testInfo, browser, async ({ server, open }) => {
    await setFades(server);
    const page = await open();
    let entry = await openGmti(page);
    for (const name of NAMES) {
      await fade(entry, name).getByRole('button', { name: `Use the default for ${FADES[name].label}`, exact: true }).click();
    }
    await save(entry);
    for (const name of NAMES) expect((await stored(server))[name], `${name}: stored without a value`).toBeUndefined();

    // Opened again, another setting changed and saved: the fades stay unset.
    entry = await openGmti(page);
    const shown = Object.fromEntries(await Promise.all(NAMES.map(async (n) => [n, await fade(entry, n).getByText(`${FADES[n].label}: the plugin's default.`, { exact: true }).count()])));
    testInfo.annotations.push({ type: 'the form opened again', description: `"the plugin's default" shown: ${JSON.stringify(shown)}` });
    console.log(`the form opened again: "the plugin's default" shown ${JSON.stringify(shown)}`);
    await entry.getByRole('textbox', { name: 'Pairing line colour', exact: true }).fill('#12AB34');
    await save(entry);
    const values = await stored(server);
    testInfo.annotations.push({ type: 'stored after another save', description: JSON.stringify(Object.fromEntries(NAMES.map((n) => [n, values[n] ?? null]))) });
    console.log(`stored after another save: ${testInfo.annotations.at(-1)?.description}`);
    expect(values.pairingColour, 'the other setting saved').toBe('#12AB34');
    for (const name of NAMES) {
      expect.soft(shown[name], `${name}: the form says "the plugin's default"`).toBe(1);
      expect.soft(values[name], `${name}: no copy of the default stored`).toBeUndefined();
    }
  });
});

test('CR-0065 part 2: a fade turned off in Settings › GMTI is stored as {"on": false}, and the plugin and the browsers get it so, with no defaults filled in for its hidden fields; "Use the default" then turns it on again', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, open }) => {
    await setFades(server);
    const page = await open();
    let entry = await openGmti(page);
    for (const name of NAMES) {
      const group = fade(entry, name);
      await group.getByRole('checkbox', { name: 'Fade in steps', exact: true }).uncheck();
      await expect(group.getByRole('textbox', { name: 'From (s)', exact: true }), `${name}: From hidden while off`).toHaveCount(0);
    }
    await save(entry);

    let values = await stored(server);
    let settings = await given(server);
    testInfo.annotations.push({ type: 'off: stored', description: JSON.stringify(Object.fromEntries(NAMES.map((n) => [n, values[n] ?? null]))) });
    testInfo.annotations.push({ type: 'off: given', description: JSON.stringify(Object.fromEntries(NAMES.map((n) => [n, settings[n] ?? null]))) });
    for (const name of NAMES) {
      expect(values[name], `${name}: stored as the model's off form`).toEqual({ on: false });
      expect(settings[name], `${name}: given as stored, no hidden field filled in`).toEqual({ on: false });
    }

    // Back to the default from off: on again, with the defaults.
    entry = await openGmti(page);
    for (const name of NAMES) {
      await fade(entry, name).getByRole('button', { name: `Use the default for ${FADES[name].label}`, exact: true }).click();
    }
    await save(entry);
    values = await stored(server);
    settings = await given(server);
    for (const name of NAMES) {
      expect(values[name], `${name}: from off to the default, stored without a value`).toBeUndefined();
      expect(settings[name], `${name}: from off to the default, on with its defaults`).toEqual(FADES[name].default);
    }
  });
});
