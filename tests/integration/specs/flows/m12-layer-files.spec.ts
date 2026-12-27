// Quick run: @plugin-layer-panel @plugin-cot @plugin-ais @persistence
// Quick run of this file alone:
//   node tests/integration/run.mjs --skip-build -- specs/flows/m12-layer-files.spec.ts
import { readFileSync, writeFileSync } from 'node:fs';
import { expect, test } from '@playwright/test';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import { stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import { assembledPlugins, installPlugins } from '../../lib/plugins.mjs';

// M12 T4, layer files (ADR-0074; the plan's point 9; C4 and L1): a whole layer exported to an emcc-layer file and
// imported into another emcc, as a copy and with the ids kept.
//   - emcc A (every plugin) has a layer in View of three objects at points where latitude ≠ longitude: one with two plugins'
//     namespaces (cot's callsign and team, ais's call sign and IMO number, written as fields the two declare editable by
//     others), one with ais's only, one with none. Its export holds every namespace, the exporter's plugins, the
//     coordinates exactly, no versions and no annotations.
//   - emcc B has every plugin but ais. The check warns that ais is not installed and that its data is kept; a copy
//     makes a new layer with new ids, the ais data untouched; the ids kept make the layer with A's ids.
//   - B's export of that layer is A's file again: the layer and every object's id and content equal; and A's check of
//     B's file finds all three unchanged.
//   - A's file without the third object, imported again into B with the ids kept, is previewed as 1 removed and 2
//     unchanged, and deletes that object only.
//   - In A's browser, the layer panel's "Export layer…" saves the same objects, and "Import layer…" checks that file,
//     previews the ids kept as all three unchanged, and imports a copy.
// Not here: the limits (64 MiB, 100 000 objects, one import per user; ECore's LayerFilesTest and the SRA's S2), a
// login's rights (LayerFilesControllerTest), Linux (T7 runs before C4, the plan's point 13).

test.describe.configure({ timeout: 300_000 });

const LAYER = 'ITA layer file';
/** The three objects: latitude ≠ longitude everywhere. */
const POINTS: Array<[number, number]> = [[17.3069, 62.3908], [16.9041, 62.2018], [17.45, 62.23]];
type State = Record<string, any>;

async function call(server: OwnServer, method: string, path: string, body?: string): Promise<{ status: number; body: any }> {
  const response = await fetch(`${server.baseUrl}${path}`, { method, headers: body === undefined ? {} : { 'Content-Type': 'application/json' }, body });
  const text = await response.text();
  let parsed: unknown = text;
  try {
    parsed = text === '' ? null : JSON.parse(text);
  } catch { /* text */ }
  return { status: response.status, body: parsed };
}

async function ok(server: OwnServer, method: string, path: string, body?: string, status = 200): Promise<any> {
  const answer = await call(server, method, path, body);
  expect(answer.status, `${method} ${path}: ${JSON.stringify(answer.body)}`).toBe(status);
  return answer.body;
}

/** The import: started, then followed until it ends; gives the ended job. */
async function importFile(server: OwnServer, workspace: string, mode: 'copy' | 'keep-ids', file: string): Promise<State> {
  const started = await ok(server, 'POST', `/api/layers/import?workspace=${encodeURIComponent(workspace)}&mode=${mode}`, file, 202);
  let job: State = {};
  await expect.poll(async () => {
    job = await ok(server, 'GET', `/api/layers/import/${started.job}`);
    return job.state;
  }, { timeout: 30_000, message: `the ${mode} import ends` }).not.toBe('running');
  expect(job.state, `the ${mode} import: ${JSON.stringify(job)}`).toBe('done');
  expect(job.layerId, 'the job names the layer it started with').toBe(started.layerId);
  return job;
}

/** The newest state of every object of a layer, by id (from a live client that sees every workspace). */
function objectsOf(live: LiveClient, layerId: string): Map<string, State> {
  const byId = new Map<string, State>();
  for (const e of live.events as State[]) {
    if (e.entityType !== 'object') continue;
    if (e.state === null) byId.delete(e.entityId);
    else if (e.state.layerId === layerId) byId.set(e.entityId, e.state);
    else byId.delete(e.entityId);
  }
  return byId;
}

/** A file's objects by id, their content only. */
function contents(file: State): Map<string, State> {
  return new Map((file.objects as State[]).map((o) => [o.id, o.content]));
}

/** View's id: the workspace of every layer without one (the SDK's Workspace.VIEW), where the layer panel's Import goes. */
const VIEW = 'core.view';

test('a layer file: two plugins\' namespaces through a copy and an ids-kept import into an emcc without one of them and out again unchanged; a re-import removing an object; the panel\'s Export layer… and Import layer… (M12 T4)', async ({ browser }, testInfo) => {
  const note = (type: string, description: string) => {
    testInfo.annotations.push({ type, description });
    console.log(`${type}: ${description}`);
  };
  await withM0(testInfo, browser, async ({ server: a, live: liveA, open }) => {
    // emcc A: the layer, in View, and its three objects.
    const layer = createLayer(LAYER, { drawOrder: 7 });
    expect(await liveA.change(layer), 'the layer').toMatchObject({ outcome: 'applied' });
    const fields: State[][] = [
      [{ plugin: 'cot', name: 'callsign', value: 'ITA-1' }, { plugin: 'cot', name: 'team', value: 'Cyan' }, { plugin: 'ais', name: 'callSign', value: 'SITA1' }, { plugin: 'ais', name: 'imo', value: 9074729 }],
      [{ plugin: 'ais', name: 'shipType', value: 70 }],
      [],
    ];
    const ids: string[] = [];
    for (const [i, at] of POINTS.entries()) {
      const object = createSymbol(layer.entityId, i, { name: `ITA ${i + 1}` }) as State;
      object.data.geometry.coordinates = at;
      if (fields[i].length > 0) object.fields = fields[i];
      expect(await liveA.change(object), `object ${i + 1}`).toMatchObject({ outcome: 'applied' });
      ids.push(object.entityId);
    }
    await expect.poll(() => objectsOf(liveA, layer.entityId).size, { message: 'the three objects in A' }).toBe(3);
    note('A\'s first object', JSON.stringify(objectsOf(liveA, layer.entityId).get(ids[0])?.extensions));

    // The export.
    const summary = await ok(a, 'GET', `/api/layers/${layer.entityId}/export/summary`);
    expect(summary, 'the export\'s summary').toMatchObject({ name: LAYER, objects: 3, fileName: `${LAYER}.emcc-layer.json` });
    const fileA = await ok(a, 'GET', `/api/layers/${layer.entityId}/export`);
    note('A\'s file: plugins', JSON.stringify(fileA.plugins));
    expect(fileA).toMatchObject({ format: 'emcc-layer', formatVersion: 1, layer: { id: layer.entityId, content: { name: LAYER } } });
    expect((fileA.plugins as State[]).map((p) => p.id), 'the exporter\'s plugins: the namespaces in the file').toEqual(expect.arrayContaining(['cot', 'ais']));
    const inA = contents(fileA);
    expect([...inA.keys()].sort(), 'every object, by its id').toEqual([...ids].sort());
    expect(inA.get(ids[0])!.extensions, 'the first object\'s two namespaces').toEqual({ cot: { callsign: 'ITA-1', team: 'Cyan' }, ais: { callSign: 'SITA1', imo: 9074729 } });
    expect(inA.get(ids[1])!.extensions, 'the second object\'s ais').toEqual({ ais: { shipType: 70 } });
    for (const [i, id] of ids.entries()) expect(inA.get(id)!.geometry.coordinates, `object ${i + 1} at longitude, latitude exactly`).toEqual(POINTS[i]);
    for (const o of fileA.objects as State[]) {
      expect(o.version, 'no versions in the file').toBeUndefined();
      expect(o.annotations, 'no annotations').toEqual([]);
    }
    const textA = JSON.stringify(fileA);

    // emcc B: every plugin but ais.
    await withOwnServers(testInfo, async (folders, start) => {
      const installed = installPlugins(folders.pluginsDir, { only: assembledPlugins().filter((id) => id !== 'ais') });
      expect(installed, 'B without ais').not.toContain('ais');
      expect(installed, 'B with cot').toContain('cot');
      const b = await start();
      const liveB = await LiveClient.open(b.baseUrl);
      await liveB.subscribe({ workspaces: ['*'] });
      try {
        const preview = await ok(b, 'POST', `/api/layers/import/check?workspace=${VIEW}`, textA);
        note('B\'s check of A\'s file', JSON.stringify(preview));
        expect(preview).toMatchObject({ layerName: LAYER, objects: 3, copy: { refusal: null }, keepIds: { refusal: null, layerExists: false, created: 3, changed: 0, unchanged: 0, removed: 0 } });
        expect(preview.warnings.join(' | '), 'ais not installed, its data kept').toMatch(/Plugins not installed here: [^|]*\bais\b[^|]*\. Their data is kept untouched\./);

        // A copy: new layer, new ids, every namespace as in the file.
        const copy = await importFile(b, VIEW, 'copy', textA);
        note('the copy', JSON.stringify(copy));
        expect(copy, 'the copy\'s job').toMatchObject({ mode: 'copy', created: 3, updated: 0, deleted: 0 });
        expect(copy.layerId, 'a new layer').not.toBe(layer.entityId);
        await expect.poll(() => objectsOf(liveB, copy.layerId).size, { message: 'the copy\'s three objects in B' }).toBe(3);
        const copied = [...objectsOf(liveB, copy.layerId).entries()];
        expect(copied.map(([id]) => id).filter((id) => ids.includes(id)), 'new ids').toEqual([]);
        const firstCopy = copied.find(([, s]) => s.properties?.name === 'ITA 1')![1];
        expect(firstCopy.extensions, 'both namespaces in the copy, ais untouched though B lacks it').toEqual(inA.get(ids[0])!.extensions);
        expect(firstCopy.geometry.coordinates, 'the copy at the same point').toEqual(POINTS[0]);

        // The ids kept: A's layer and object ids.
        const kept = await importFile(b, VIEW, 'keep-ids', textA);
        expect(kept, 'the ids-kept job').toMatchObject({ mode: 'keep-ids', layerId: layer.entityId, created: 3, updated: 0, deleted: 0 });
        await expect.poll(() => [...objectsOf(liveB, layer.entityId).keys()].sort(), { message: 'A\'s ids in B' }).toEqual([...ids].sort());

        // Out of B again: A's file.
        const fileB = await ok(b, 'GET', `/api/layers/${layer.entityId}/export`);
        note('B\'s file: plugins', JSON.stringify(fileB.plugins));
        expect(fileB.layer.id, 'the layer\'s id').toBe(fileA.layer.id);
        expect(fileB.layer.content, 'the layer\'s content').toEqual(fileA.layer.content);
        expect(Object.fromEntries(contents(fileB)), 'every object\'s id and content, ais included, as A exported them').toEqual(Object.fromEntries(inA));
        const back = await ok(a, 'POST', `/api/layers/import/check?workspace=${VIEW}`, JSON.stringify(fileB));
        expect(back.keepIds, 'A finds B\'s file unchanged').toMatchObject({ refusal: null, layerExists: true, created: 0, changed: 0, unchanged: 3, removed: 0 });

        // A's file without the third object, again with the ids kept: that object is deleted, the others stay.
        const less = JSON.stringify({ ...fileA, objects: (fileA.objects as State[]).filter((o) => o.id !== ids[2]) });
        const again = await ok(b, 'POST', `/api/layers/import/check?workspace=${VIEW}`, less);
        expect(again.keepIds, 'the re-import\'s preview').toMatchObject({ refusal: null, layerExists: true, created: 0, changed: 0, unchanged: 2, removed: 1 });
        const removing = await importFile(b, VIEW, 'keep-ids', less);
        expect(removing, 'the re-import').toMatchObject({ created: 0, updated: 0, deleted: 1 });
        await expect.poll(() => [...objectsOf(liveB, layer.entityId).keys()].sort(), { message: 'the third object gone from B' }).toEqual([ids[0], ids[1]].sort());
        expect(objectsOf(liveB, copy.layerId).size, 'the copy untouched').toBe(3);
        expect(objectsOf(liveA, layer.entityId).size, 'A untouched').toBe(3);
        await liveB.close();
        await stopOwnServer(b);
      } finally {
        await liveB.close().catch(() => undefined);
      }
    });

    // A's browser: the layer panel's two items and the shell's dialogs.
    const page = await open();
    await page.getByRole('button', { name: `More actions for ${LAYER}` }).click();
    await page.getByRole('menuitem', { name: 'Export layer…' }).click();
    const exportDialog = page.getByRole('dialog', { name: 'Export layer' });
    await expect(exportDialog, 'the export dialog: name, count and highest classification').toContainText(LAYER);
    await expect(exportDialog).toContainText('Highest classification');
    const [download] = await Promise.all([page.waitForEvent('download'), exportDialog.getByRole('button', { name: 'Export' }).click()]);
    expect(download.suggestedFilename(), 'the file\'s name').toBe(`${LAYER}.emcc-layer.json`);
    const saved = testInfo.outputPath('saved.emcc-layer.json');
    await download.saveAs(saved);
    const fromPanel = JSON.parse(readFileSync(saved, 'utf8'));
    expect(Object.fromEntries(contents(fromPanel)), 'the panel\'s file holds the API\'s objects').toEqual(Object.fromEntries(inA));
    await exportDialog.getByRole('button', { name: /Close|Cancel/ }).click();

    await page.getByRole('button', { name: 'Import layer…' }).click();
    const importDialog = page.getByRole('dialog', { name: 'Import layer' });
    const chosen = testInfo.outputPath('chosen.emcc-layer.json');
    writeFileSync(chosen, readFileSync(saved));
    await importDialog.locator('input[type=file]').setInputFiles(chosen);
    await expect(importDialog, 'the preview').toContainText(`The layer ${LAYER} with 3 objects`);
    await expect(importDialog.getByRole('radio', { name: /The ids kept/ }), 'the ids kept: the layer is already here').toBeEnabled();
    await expect(importDialog, 'the ids kept would leave all three unchanged').toContainText('Updates the layer: 0 new objects, 0 changed objects, 3 unchanged objects, 0 objects removed.');
    await importDialog.getByRole('radio', { name: /A copy/ }).check();
    await importDialog.getByRole('button', { name: 'Import' }).click();
    await expect(importDialog, 'the copy imported').toContainText(`Imported ${LAYER}: 3 objects created, 0 updated, 0 deleted.`, { timeout: 30_000 });
    await importDialog.getByRole('button', { name: 'Close' }).click();
    await expect.poll(() => (liveA.events as State[]).filter((e) => e.entityType === 'layer' && e.state?.name === LAYER).map((e) => e.entityId).filter((v, i, all) => all.indexOf(v) === i).length, { message: 'two layers of that name in A' }).toBe(2);
  });
});
