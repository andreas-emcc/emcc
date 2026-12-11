// Quick run: @plugin-simulator @plugin-uav-simulation
// Quick run of this file alone: node tests/integration/run.mjs --skip-build -- specs/flows/m11-simulation.spec.ts
import { readFileSync } from 'node:fs';
import { expect, test, type Locator, type Page } from '@playwright/test';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { withM0, type LonLat } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';

// The simulations of M11 (T1; the simulator's N2, N3 and N5, uav-simulation's V2, V3 and V5; owner APS A: "Scenario" is
// "Simulation" in what a user sees), each test on the run's plugins with a server of its own:
//   1. A uav-simulation camera on a Simulation track, aiming at another, exported in the browser (Simulation › Export
//      simulation…) as "<name>.emcc-simulation.json", format version 2 with the cameras' part; imported "As new": the
//      import's own dialog shows its progress to its end (each step's "n of N", Close greyed meanwhile; recorded as it
//      changes) and then "Done: …" with "1 camera added, stopped"; the camera is on the new platform, aiming at the new
//      target, stopped. Then the same file as an old "<name>.emcc-scenario.json" (version 1, no cameras) is imported
//      "As new": its tracks come back, and the camera of the first import is removed, with the note "Cameras removed:
//      the file has none" (owner ARA A, 2026-12-08: "As new" removes the cameras already there, also from an old file).
//   2. A camera moved to another platform in its settings (V3): "Use selection as the platform" with another track
//      selected puts its name in Platform, Save stores it, the target stays; the form is then "Camera on <new>".

test.describe.configure({ timeout: 300_000 });

const SIMULATION = 'simulator.simulation';
type State = Record<string, any>;

function trackRequest(layerId: string, name: string, at: LonLat) {
  const track = createSymbol(layerId, 0, { name }) as any;
  track.data.geometry.coordinates = at;
  track.data.symbol = { standard: 'APP-6B', sidc: 'SFGPUCI--------' };
  return track;
}

async function applied(client: LiveClient, request: { entityType: string; operation: string }): Promise<void> {
  const outcome = await client.change(request);
  expect(outcome, `${request.entityType} ${request.operation}: ${JSON.stringify(outcome.rejection ?? '')}`).toMatchObject({ outcome: 'applied' });
}

async function api(server: OwnServer, method: string, path: string, body?: unknown): Promise<{ status: number; body: any }> {
  const response = await fetch(`${server.baseUrl}/api/plugins/${path}`, {
    method, headers: body === undefined ? {} : { 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  return { status: response.status, body: text === '' ? null : JSON.parse(text) };
}

async function cameras(server: OwnServer): Promise<State[]> {
  const answer = await api(server, 'GET', 'uav-simulation/cameras');
  expect(answer.status, 'GET the cameras').toBe(200);
  return Array.isArray(answer.body) ? answer.body : answer.body.cameras;
}

/** The Simulation workspace's layers and objects, from a fresh snapshot. */
async function simulationPicture(server: OwnServer): Promise<{ layers: State[]; objects: State[] }> {
  const client = await LiveClient.open(server.baseUrl);
  try {
    const snapshot = await client.subscribe({ workspaces: [SIMULATION] });
    const layers = (snapshot.layers as State[]).filter((l) => l.workspace === SIMULATION);
    const ids = new Set(layers.map((l) => l.id));
    return { layers, objects: (snapshot.objects as State[]).filter((o) => ids.has(o.layerId)) };
  } finally {
    await client.close();
  }
}

const nameOf = (o: State): string => o.properties?.name ?? '';

async function toSimulation(page: Page): Promise<void> {
  const tab = page.getByRole('tablist', { name: 'Views' }).getByRole('tab', { name: 'Simulation', exact: true });
  await tab.click();
  await expect(tab).toHaveAttribute('aria-selected', 'true');
}

/** The Simulation item of the top bar: its menu, its file input, and an import's own dialog. */
function simulationItem(page: Page) {
  return {
    choose: async (item: string) => {
      await page.getByRole('banner').getByRole('button', { name: 'Simulation', exact: true }).click();
      await page.getByRole('menu', { name: 'Simulation', exact: true }).getByRole('menuitem', { name: item, exact: true }).click();
    },
    input: page.getByLabel('Simulation file', { exact: true }),
    result: (name: string) => page.getByRole('dialog', { name: `Import ${name}`, exact: true }),
  };
}

/** Starts an import "As new" of `text` as `file` (its name in the file: `name`) and confirms the deletion. */
async function importAsNew(page: Page, file: string, name: string, text: string): Promise<void> {
  await simulationItem(page).input.setInputFiles({ name: file, mimeType: 'application/json', buffer: Buffer.from(text) });
  const ask = page.getByRole('alertdialog', { name: `Import ${name}`, exact: true });
  await expect(ask.getByRole('combobox', { name: 'Import', exact: true }).locator('option:checked')).toHaveText('As new');
  await ask.getByRole('button', { name: 'Import', exact: true }).click();
  const confirm = page.getByRole('alertdialog', { name: 'Import as new', exact: true });
  await confirm.getByRole('button', { name: 'Delete and import', exact: true }).click();
}

/** Waits for the import's "Done: …", returns the dialog's text, closes it. */
async function done(page: Page, name: string, check: (dialog: Locator) => Promise<void> = async () => {}): Promise<string> {
  const dialog = simulationItem(page).result(name);
  await expect(dialog.getByText(/^Done: \d+ created, \d+ deleted$/), `the import of ${name} at its end`).toBeVisible({ timeout: 120_000 });
  const text = ((await dialog.textContent()) ?? '').replace(/\s+/g, ' ').trim();
  await check(dialog);
  await dialog.getByRole('button', { name: 'Close', exact: true }).click();
  await expect(dialog).toHaveCount(0);
  return text;
}

/** Records, in the page, every text of the import dialog's progress line and whether Close was greyed then. */
async function recordProgress(page: Page, name: string): Promise<() => Promise<Array<{ text: string; closeDisabled: boolean }>>> {
  await page.evaluate((label) => {
    const seen: Array<{ text: string; closeDisabled: boolean }> = [];
    (window as any).__itaProgress = seen;
    const look = () => {
      const dialog = document.querySelector(`dialog[aria-label="${label}"]`);
      const bar = dialog?.querySelector('progress[aria-label="Import progress"]');
      if (!dialog || !bar) return;
      const text = (bar.nextElementSibling?.textContent ?? '').trim();
      const close = Array.from(dialog.querySelectorAll('button')).find((b) => b.textContent?.trim() === 'Close');
      if (seen.length === 0 || seen[seen.length - 1].text !== text) seen.push({ text, closeDisabled: close?.disabled ?? false });
    };
    new MutationObserver(look).observe(document.body, { subtree: true, childList: true, characterData: true, attributes: true });
  }, `Import ${name}`);
  return () => page.evaluate(() => (window as any).__itaProgress);
}

test('a camera in a simulation (N3, V2; N2, N5, APS A): exported as "<name>.emcc-simulation.json", version 2 with the cameras\' part; imported "As new" with the import\'s progress to its end and "1 camera added, stopped", the camera on the new platform aiming at the new target; an old ".emcc-scenario.json" (version 1, no cameras) still imported "As new", removing the camera (ARA A)', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, open }) => {
    const all = await LiveClient.open(server.baseUrl);
    await all.subscribe({ workspaces: ['*'] });
    let hawkId = '';
    let tankId = '';
    try {
      const layer = createLayer('ITA cameras', { workspace: SIMULATION, drawOrder: 1 });
      await applied(all, layer);
      const hawk = trackRequest(layer.entityId, 'Hawk', [17.31, 62.42]);
      const tank = trackRequest(layer.entityId, 'Tank', [17.36, 62.39]);
      await applied(all, hawk);
      await applied(all, tank);
      hawkId = hawk.entityId;
      tankId = tank.entityId;
      // Enough tracks for the progress to show steps (up to 8 requests at a time).
      for (let i = 0; i < 60; i++) await applied(all, trackRequest(layer.entityId, `Filler ${i + 1}`, [17.0 + i * 0.01, 62.0 + i * 0.005]));
    } finally {
      await all.close();
    }
    const made = await api(server, 'POST', 'uav-simulation/cameras', { platform: hawkId, mode: 'trackObject', target: tankId });
    expect(made.status, `the camera: ${JSON.stringify(made.body)}`).toBe(200);

    // Exported in the browser.
    const page = await open();
    await toSimulation(page);
    await simulationItem(page).choose('Export simulation…');
    const exportDialog = page.getByRole('alertdialog', { name: 'Export simulation', exact: true });
    await exportDialog.getByRole('textbox', { name: 'Simulation name', exact: true }).fill('ITA cameras');
    const download = page.waitForEvent('download');
    await exportDialog.getByRole('button', { name: 'Export', exact: true }).click();
    const file = await download;
    expect(file.suggestedFilename(), 'the file name (N5)').toBe('ITA cameras.emcc-simulation.json');
    const text = readFileSync((await file.path())!, 'utf8');
    const exported = JSON.parse(text);
    expect(exported, 'format version 2 (N3)').toMatchObject({ format: 'emcc-simulator-scenario', version: 2, name: 'ITA cameras' });
    expect(exported.cameras, 'the cameras\' part, uav-simulation\'s cameras file').toMatchObject({ kind: 'uav-simulation.cameras', formatVersion: 1 });
    expect(exported.cameras.cameras, 'the camera, its platform and target by id and name').toMatchObject([{ platform: { id: hawkId, name: 'Hawk' }, target: { id: tankId, name: 'Tank' } }]);
    testInfo.annotations.push({ type: 'the exported camera', description: JSON.stringify(exported.cameras.cameras[0]) });

    // Imported "As new", its progress recorded as it changes.
    const progress = await recordProgress(page, 'ITA cameras');
    await importAsNew(page, 'ITA cameras.emcc-simulation.json', 'ITA cameras', text);
    const result = await done(page, 'ITA cameras', async (dialog) => {
      await expect(dialog.getByRole('list', { name: 'Notes' }), 'the camera added').toContainText('1 camera added, stopped');
    });
    testInfo.annotations.push({ type: 'as new', description: result });
    const steps = await progress();
    testInfo.annotations.push({ type: 'the progress, as it changed', description: steps.map((s) => s.text).join(' | ') });
    console.log(`the progress, as it changed: ${steps.map((s) => s.text).join(' | ')}`);
    expect(steps.length, 'the progress showed').toBeGreaterThan(1);
    const parsed = steps.map((s) => /^(Starting|Deleting|Layers|Objects|Routes|Locks|Simulator|Cameras): (\d+) of (\d+)$/.exec(s.text));
    for (const [i, p] of parsed.entries()) expect(p, `"${steps[i].text}": "<step>: n of N"`).not.toBeNull();
    for (const s of steps) expect(s.closeDisabled, `Close greyed at "${s.text}"`).toBe(true);
    const counts = parsed.map((p) => ({ done: Number(p![2]), total: Number(p![3]) }));
    for (let i = 1; i < counts.length; i++) expect(counts[i].done, `the count goes up: ${steps[i].text}`).toBeGreaterThanOrEqual(counts[i - 1].done);
    for (const c of counts) expect(c.done, 'n ≤ N').toBeLessThanOrEqual(c.total);
    expect(parsed.map((p) => p![1]), 'the steps through to the cameras').toEqual(expect.arrayContaining(['Objects', 'Cameras']));

    const picture = await simulationPicture(server);
    const newHawk = picture.objects.find((o) => nameOf(o) === 'Hawk')!;
    const newTank = picture.objects.find((o) => nameOf(o) === 'Tank')!;
    expect(newHawk.id, 'a new Hawk').not.toBe(hawkId);
    expect(newTank.id, 'a new Tank').not.toBe(tankId);
    const after = await cameras(server);
    testInfo.annotations.push({ type: 'the cameras after "As new"', description: JSON.stringify(after.map((c) => ({ platform: c.platform, platformName: c.platformName, target: c.settings?.target, targetName: c.targetName, state: c.state }))) });
    expect(after, 'one camera').toHaveLength(1);
    expect(after[0], 'on the new Hawk, aiming at the new Tank').toMatchObject({ platform: newHawk.id, platformName: 'Hawk', settings: expect.objectContaining({ target: newTank.id }) });
    expect(String(after[0].state), 'stopped').toMatch(/stop/i);

    // An old file: version 1, "<name>.emcc-scenario.json", no cameras.
    const { cameras: _cameras, ...rest } = exported;
    const old = JSON.stringify({ ...rest, version: 1, name: 'ITA old' });
    await importAsNew(page, 'ITA old.emcc-scenario.json', 'ITA old', old);
    const oldResult = await done(page, 'ITA old', async (dialog) => {
      await expect(dialog.getByRole('list', { name: 'Notes' }), 'the cameras removed (ARA A)').toContainText('Cameras removed: the file has none');
    });
    testInfo.annotations.push({ type: 'the old file', description: oldResult });
    const oldPicture = await simulationPicture(server);
    expect(oldPicture.objects.map(nameOf).filter((n) => !n.startsWith('Filler')).sort(), 'its tracks').toEqual(['Hawk', 'Tank']);
    expect(oldPicture.objects.filter((o) => nameOf(o).startsWith('Filler')), 'and its fillers').toHaveLength(60);
    // The camera of the first import is removed, not left with its platform gone (owner ARA A).
    const left = await cameras(server);
    expect(left.map((c) => ({ platformName: c.platformName, state: c.state })), 'no camera left after "As new" from a file without cameras').toEqual([]);
  });
});

test('a camera moved to another platform in its settings (V3, V4): "Use selection as the platform" with another track selected puts its name in Platform, Save stores it and keeps the target; the form is then "Camera on <new platform>"', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, open }) => {
    const all = await LiveClient.open(server.baseUrl);
    await all.subscribe({ workspaces: ['*'] });
    const layer = createLayer('ITA move', { workspace: SIMULATION, drawOrder: 1 });
    const hawk = trackRequest(layer.entityId, 'Hawk', [17.31, 62.42]);
    const eagle = trackRequest(layer.entityId, 'Eagle', [17.2, 62.45]);
    const tank = trackRequest(layer.entityId, 'Tank', [17.36, 62.39]);
    try {
      await applied(all, layer);
      for (const t of [hawk, eagle, tank]) await applied(all, t);
    } finally {
      await all.close();
    }
    const made = await api(server, 'POST', 'uav-simulation/cameras', { platform: hawk.entityId, mode: 'trackObject', target: tank.entityId });
    expect(made.status, `the camera: ${JSON.stringify(made.body)}`).toBe(200);

    const page = await open();
    await toSimulation(page);
    const toggle = page.locator('section.panel > header .panel-toggle', { hasText: 'Cameras' }).filter({ visible: true }).first();
    await expect(toggle).toBeVisible();
    if ((await toggle.getAttribute('aria-expanded')) === 'false') await toggle.click();
    const panel = page.getByRole('region', { name: 'Cameras', exact: true }).first();
    await panel.getByRole('list', { name: 'Cameras' }).getByRole('button').first().click();
    const form = panel.getByRole('form', { name: 'Camera on Hawk', exact: true });
    await expect(form).toBeVisible();
    const platform = form.getByRole('textbox', { name: 'Platform', exact: true });
    await expect(platform).toHaveValue('Hawk');
    const useAsPlatform = form.getByRole('button', { name: 'Use selection as the platform', exact: true });
    await expect(useAsPlatform, 'nothing selected').toBeDisabled();
    await expect(form.getByRole('button', { name: 'Use selection as the target', exact: true }), 'V4: the target\'s button named').toHaveCount(1);

    await page.evaluate((id) => (window as any).__itaProbe.mapView.selection.set([id]), eagle.entityId);
    await expect(useAsPlatform, 'Eagle selected').toBeEnabled();
    await useAsPlatform.click();
    await expect(platform, 'Eagle in Platform').toHaveValue('Eagle');
    await form.getByRole('button', { name: 'Save', exact: true }).click();

    await expect.poll(async () => (await cameras(server))[0]?.platform, { message: 'stored on Eagle', timeout: 10_000 }).toBe(eagle.entityId);
    const [camera] = await cameras(server);
    testInfo.annotations.push({ type: 'the camera after the move', description: JSON.stringify({ platform: camera.platform, platformName: camera.platformName, target: camera.settings?.target }) });
    expect(camera, 'its target kept').toMatchObject({ platformName: 'Eagle', settings: expect.objectContaining({ target: tank.entityId }) });
    await expect(panel.getByRole('form', { name: 'Camera on Eagle', exact: true }), 'the form names the new platform').toBeVisible();
  }, { probe: true });
});
