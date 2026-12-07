// Quick run: @settings @plugin-cot
// Quick run of this file alone: node tests/integration/run.mjs --skip-build -- specs/flows/m10-settings-transfer.spec.ts
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { setLinks } from '../../lib/cot';
import { createLayer } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import { root } from '../../lib/server.mjs';

// M10 C2's specs (ADR-0065; server/README.md, "Settings export and import"; MCA, 2026-11-24, from T1): an installation's
// settings exported to one file and imported from one. The export holds what an admin set (cot's links with cot's
// version, a data type's behaviour, the default look, the premade labels) and nothing else: no layers, no credentials.
// The import applies or skips each top-level setting whole and says why (not-installed, unknown, invalid with the
// schema's message, refused by the labeling check), then warns of a TLS credential not here, a picked layer not here
// (saying whether a layer of its name is) and a plugin of another version. A file that is not JSON, nests over 64
// deep, has no or another format or a newer one is refused whole with 400, over 1 MiB with 413, and changes nothing.
// The import's Origin check. In the browser: Settings › Export and import downloads the file, imports one after one
// question and shows the report, and refuses while an entry has unsaved edits. settings.admin with login:
// keycloak/settings-transfer.spec.ts.

test.describe.configure({ timeout: 180_000 });

type Skip = { where: string; setting: string; reason: string; detail: string };
type Report = { applied: number; skipped: Skip[]; warnings: string[] };
type Base = { baseUrl: string };

const COT_VERSION = JSON.parse(readFileSync(join(root, 'plugins', 'cot', 'plugin.json'), 'utf8')).version as string;

async function exportFile(server: Base): Promise<{ status: number; disposition: string; file: any }> {
  const r = await fetch(`${server.baseUrl}/api/settings/export`);
  return { status: r.status, disposition: r.headers.get('content-disposition') ?? '', file: await r.json() };
}

async function importText(server: Base, text: string, headers: Record<string, string> = {}): Promise<{ status: number; body: any }> {
  const r = await fetch(`${server.baseUrl}/api/settings/import`, { method: 'POST', headers: { 'Content-Type': 'application/json', ...headers }, body: text });
  const raw = await r.text();
  let body: unknown = raw;
  try { body = JSON.parse(raw); } catch { /* not JSON: kept as text */ }
  return { status: r.status, body };
}

async function importFile(server: Base, file: unknown): Promise<Report> {
  const r = await importText(server, JSON.stringify(file));
  expect(r.status, `import: ${JSON.stringify(r.body)}`).toBe(200);
  return r.body as Report;
}

async function put(server: Base, path: string, body: unknown): Promise<void> {
  const r = await fetch(`${server.baseUrl}${path}`, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  expect(r.status, `PUT ${path}: ${await r.clone().text()}`).toBe(200);
}

/** The installation's default look, as everyone reads it (/api/config). */
async function look(server: Base): Promise<string> {
  return (await (await fetch(`${server.baseUrl}/api/config`)).json()).defaultLook;
}

async function cotValues(server: Base): Promise<Record<string, any>> {
  return (await (await fetch(`${server.baseUrl}/api/settings/plugins/cot`)).json()).values;
}

const LABELING = { policies: { NATO: { releasableTo: ['SWE', 'NOR'], labels: [{ policyIdentifier: { name: 'NATO' }, classification: 'SECRET' }] } } };

/** What an admin sets before the export: cot's links (one picking a layer), cot.cot's behaviour, the default look, the premade labels. */
async function setUp(server: Base, live: any): Promise<{ layerId: string }> {
  const layer = createLayer('ITA Target', { drawOrder: 1 });
  expect(await live.change(layer)).toMatchObject({ outcome: 'applied' });
  await setLinks(server, [{ name: 'ita-transfer', port: 1, enabled: false, targetLayer: { id: layer.entityId, name: 'ITA Target' } } as any], { idleTimeoutSeconds: 120 });
  await put(server, '/api/settings/data-types/cot.cot', { fadeWhenExpired: true, expiresAfterSeconds: 600 });
  await put(server, '/api/settings/general', { defaultLook: 'chart-room' });
  await put(server, '/api/settings/labeling', LABELING);
  return { layerId: layer.entityId };
}

test('the export (ADR-0065 point 1): emcc-settings-<date>.json, format emcc-settings/1 with the release\'s name and commit, cot\'s stored settings with its version, the data type\'s behaviour, the default look and the premade labels; no layers, no credentials; imported back unchanged it applies each unit and warns of nothing', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, live }) => {
    const { layerId } = await setUp(server, live);
    const health = await (await fetch(`${server.baseUrl}/api/health`)).json();
    const { status, disposition, file } = await exportFile(server);
    testInfo.annotations.push({ type: 'export', description: JSON.stringify(file) });
    expect(status).toBe(200);
    expect(disposition, 'a download named by the day').toMatch(new RegExp(`attachment; filename="?emcc-settings-${new Date().toISOString().slice(0, 10)}\\.json"?`));
    expect(file.format).toBe('emcc-settings/1');
    expect(file.emcc.name, 'the release\'s name').toBe(health.version.name);
    if (health.version.commit !== undefined) expect(file.emcc.commit, 'the release\'s commit').toBe(health.version.commit);
    expect(file.plugins.cot.version, 'cot\'s version').toBe(COT_VERSION);
    expect(file.plugins.cot.settings.idleTimeoutSeconds).toBe(120);
    expect(file.plugins.cot.settings.links).toEqual([expect.objectContaining({ name: 'ita-transfer', enabled: false, targetLayer: { id: layerId, name: 'ITA Target' } })]);
    expect(file.dataTypes['cot.cot']).toEqual({ expiresAfterSeconds: 600, fadeWhenExpired: true });
    expect(file.general).toEqual({ defaultLook: 'chart-room' });
    expect(file.labeling).toEqual(LABELING);
    expect(Object.keys(file).sort(), 'nothing else at the top').toEqual(expect.arrayContaining(['format', 'emcc', 'plugins', 'dataTypes']));
    for (const not of ['layers', 'compute', 'credentials', 'properties']) expect(Object.keys(file), `no ${not}`).not.toContain(not);
    expect(JSON.stringify(file), 'no layer of the store, only the picked id').not.toMatch(/"drawOrder"/);
    expect(Object.keys(file.plugins), 'only what an admin set').toEqual(['cot']);

    // Changed here, then the file imported: each unit back, no skips, no warnings (the picked layer is here).
    await setLinks(server, [], { idleTimeoutSeconds: 300 });
    await put(server, '/api/settings/general', { defaultLook: 'signal' });
    const report = await importFile(server, file);
    testInfo.annotations.push({ type: 'report', description: JSON.stringify(report) });
    // cot's two stored units (links, idleTimeoutSeconds), cot.cot, the look, the labels.
    expect(report).toEqual({ applied: Object.keys(file.plugins.cot.settings).length + 3, skipped: [], warnings: [] });
    expect((await cotValues(server)).links).toEqual(file.plugins.cot.settings.links);
    expect((await cotValues(server)).idleTimeoutSeconds).toBe(120);
    expect((await look(server))).toBe('chart-room');
    // The server log has the report with the admin's name.
    await expect.poll(() => readFileSync(server.logFile, 'utf8'), { message: 'the import in the log' }).toMatch(/User \S+ imported settings: \d+ applied, 0 skipped/);
  });
});

test('the import\'s skips (ADR-0065 point 2): a plugin and a data type not installed, a setting unknown to cot, invalid values with the schema\'s message, premade labels refused by the labeling check; each skipped whole while the others in the file are applied', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, live }) => {
    await setUp(server, live);
    const { file } = await exportFile(server);
    const before = await cotValues(server);
    file.plugins['ita-not-here'] = { version: '1.0.0', settings: { mode: 'fast', size: 3 } };
    file.plugins.cot.settings = { ...file.plugins.cot.settings, itaUnknown: true, idleTimeoutSeconds: 0, maxEventBytes: before.maxEventBytes, writeStallSeconds: 'soon' };
    file.dataTypes['ita.none'] = { fadeWhenExpired: false };
    file.dataTypes['cot.cot'] = { fadeWhenExpired: 'yes' };
    file.general = { defaultLook: 'ita-look' };
    file.display = 5;
    file.labeling = { policies: { ITA: { releasableTo: [], labels: [] } } };
    const report = await importFile(server, file);
    testInfo.annotations.push({ type: 'report', description: JSON.stringify(report) });
    const skip = (where: string, setting: string) => report.skipped.find((s) => s.where === where && s.setting === setting);
    expect(skip('ita-not-here', 'mode'), 'a plugin not installed, each of its settings').toMatchObject({ reason: 'not-installed' });
    expect(skip('ita-not-here', 'size')).toMatchObject({ reason: 'not-installed' });
    expect(skip('cot', 'itaUnknown'), 'a setting cot does not have').toMatchObject({ reason: 'unknown' });
    expect(skip('cot', 'idleTimeoutSeconds'), 'below the minimum').toMatchObject({ reason: 'invalid' });
    expect(skip('cot', 'idleTimeoutSeconds')!.detail, 'the schema\'s message').not.toBe('');
    expect(skip('cot', 'writeStallSeconds'), 'not an integer').toMatchObject({ reason: 'invalid' });
    expect(skip('Data types', 'ita.none'), 'a data type no plugin declares').toMatchObject({ reason: 'not-installed' });
    expect(skip('Data types', 'cot.cot'), 'a behaviour that is not one').toMatchObject({ reason: 'invalid' });
    expect(skip('General', 'defaultLook'), 'a look that is not one').toMatchObject({ reason: 'invalid' });
    expect(skip('Display', 'display defaults'), 'display defaults that are not an object').toMatchObject({ reason: 'invalid' });
    expect(skip('Labeling', 'premade labels'), 'a policy the definitions do not have').toMatchObject({ reason: 'refused' });
    expect(report.skipped, 'nothing else skipped').toHaveLength(10);
    // Applied: cot's other stored settings (its links and maxEventBytes among them), each whole; the skipped ones kept as they were.
    const cotApplied = Object.keys(file.plugins.cot.settings).filter((k) => !['itaUnknown', 'idleTimeoutSeconds', 'writeStallSeconds'].includes(k));
    expect(cotApplied, 'links and maxEventBytes in the file').toEqual(expect.arrayContaining(['links', 'maxEventBytes']));
    expect(report.applied, `cot's ${cotApplied.join(', ')}`).toBe(cotApplied.length);
    const after = await cotValues(server);
    expect(after.idleTimeoutSeconds, 'kept').toBe(120);
    expect(after.writeStallSeconds, 'kept').toBe(before.writeStallSeconds);
    expect(after).not.toHaveProperty('itaUnknown');
    expect((await look(server)), 'kept').toBe('chart-room');
    expect((await (await fetch(`${server.baseUrl}/api/settings/labeling`)).json()).policies, 'kept').toEqual(LABELING.policies);
  });
});

test('the import\'s warnings (ADR-0065 point 3): a TLS credential not in settings/credentials/, a picked layer whose id is not here (with and without a layer of its name), a plugin of another version; the settings are applied all the same', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, live }) => {
    const { layerId } = await setUp(server, live);
    const { file } = await exportFile(server);
    file.plugins.cot.version = '0.0.1';
    const gone = '00000000-0000-4000-8000-000000000001';
    const renamed = '00000000-0000-4000-8000-000000000002';
    file.plugins.cot.settings.links = [
      { name: 'ita-tls', direction: 'in', transport: 'tls', host: '127.0.0.1', port: 1, enabled: false, tlsCredential: 'ita-missing-credential' },
      { name: 'ita-gone', direction: 'in', host: '127.0.0.1', port: 1, enabled: false, targetLayer: { id: gone, name: 'ITA Gone' } },
      { name: 'ita-renamed', direction: 'in', host: '127.0.0.1', port: 1, enabled: false, targetLayer: { id: renamed, name: 'ITA Target' } },
      { name: 'ita-here', direction: 'in', host: '127.0.0.1', port: 1, enabled: false, targetLayer: { id: layerId, name: 'ITA Target' } },
    ];
    const report = await importFile(server, file);
    testInfo.annotations.push({ type: 'report', description: JSON.stringify(report) });
    expect(report.skipped, 'nothing skipped').toEqual([]);
    expect(report.warnings, 'another version').toContainEqual(`plugin cot: the file is from version 0.0.1, this installation has ${COT_VERSION}`);
    expect(report.warnings, 'the credential').toContainEqual('plugin cot, /links/0/tlsCredential: the TLS credential "ita-missing-credential" is not in settings/credentials/ here');
    expect(report.warnings, 'a layer not here').toContainEqual(`plugin cot, /links/1/targetLayer: the layer ${gone} ("ITA Gone") is not here`);
    expect(report.warnings, 'a layer not here, one of its name is').toContainEqual(`plugin cot, /links/2/targetLayer: the layer ${renamed} ("ITA Target") is not here; a layer of that name is: choose it in the form`);
    expect(report.warnings, 'nothing for the layer that is here').toHaveLength(4);
    expect((await cotValues(server)).links.map((l: any) => l.name), 'applied all the same').toEqual(['ita-tls', 'ita-gone', 'ita-renamed', 'ita-here']);
  });
});

test('whole-file refusals (ADR-0065 points 1 and 4): not JSON, nested over 64 deep, no format, another format, a newer format: 400 with the problem; over 1 MiB: 413; each changes nothing. The import\'s Origin check: 403 from another origin', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, live }) => {
    await setUp(server, live);
    const { file } = await exportFile(server);
    const changed = { ...file, general: { defaultLook: 'signal' } };
    const nested = (depth: number) => { let v: unknown = 1; for (let i = 1; i < depth; i++) v = [v]; return v; };
    const cases: Array<[string, string, number, RegExp]> = [
      ['not JSON', '{"format": "emcc-settings/1", ', 400, /not JSON, or nested more than 64 deep/],
      ['nested 65 deep', JSON.stringify({ ...changed, deep: nested(65) }), 400, /nested more than 64 deep/],
      ['no format', JSON.stringify({ ...changed, format: undefined }), 400, /has no "format": "emcc-settings\/1"/],
      ['another format', JSON.stringify({ ...changed, format: 'other-settings/1' }), 400, /has no "format": "emcc-settings\/1"/],
      ['format 0', JSON.stringify({ ...changed, format: 'emcc-settings/0' }), 400, /its format is emcc-settings\/0/],
      ['a newer format', JSON.stringify({ ...changed, format: 'emcc-settings/2' }), 400, /newer format \(emcc-settings\/2\)/],
      ['over 1 MiB', JSON.stringify({ ...changed, padding: 'x'.repeat(1024 * 1024) }), 413, /more than 1048576 bytes/],
    ];
    for (const [what, text, status, problem] of cases) {
      const r = await importText(server, text);
      testInfo.annotations.push({ type: what, description: `${r.status} ${JSON.stringify(r.body)}` });
      expect(r.status, what).toBe(status);
      expect(r.body.problems?.map((p: { problem: string }) => p.problem).join(' '), `${what}: the problem`).toMatch(problem);
    }
    // 64 deep is still read: the root object and 63 arrays.
    expect((await importText(server, JSON.stringify({ ...file, deep: nested(64) }))).status, '64 deep is read').toBe(200);
    expect((await look(server)), 'nothing changed').toBe('chart-room');

    const other = await importText(server, JSON.stringify(changed), { Origin: 'http://ita.invalid' });
    expect(other.status, 'another origin').toBe(403);
    expect((await look(server)), 'nothing changed').toBe('chart-room');
  });
});

test('Settings › Export and import in the browser: Export downloads the server\'s file; Import asks once, then shows the report with the skipped settings and the warnings; refused while an entry has unsaved edits', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, live, open }) => {
    await setUp(server, live);
    const page = await open();
    await page.goto('/#settings/transfer');
    const section = page.getByRole('region', { name: 'Export and import' });
    await expect(section.getByRole('heading', { name: 'Export and import', level: 2 })).toBeVisible({ timeout: 30_000 });

    // Export: the server's file, under its name.
    const downloading = page.waitForEvent('download');
    await section.getByRole('button', { name: 'Export', exact: true }).click();
    const download = await downloading;
    const name = `emcc-settings-${new Date().toISOString().slice(0, 10)}.json`;
    expect(download.suggestedFilename()).toBe(name);
    const saved = testInfo.outputPath(name);
    await download.saveAs(saved);
    const file = JSON.parse(readFileSync(saved, 'utf8'));
    expect(file).toMatchObject({ format: 'emcc-settings/1', general: { defaultLook: 'chart-room' } });
    await expect(section.getByText(`Exported to ${name}.`)).toBeVisible();

    // Import: a changed copy, one question, then the report.
    file.general.defaultLook = 'signal';
    file.plugins.cot.settings.itaUnknown = 1;
    file.plugins.cot.version = '0.0.1';
    const changed = testInfo.outputPath('ita-changed.json');
    writeFileSync(changed, JSON.stringify(file));
    const choosing = page.waitForEvent('filechooser');
    await section.getByRole('button', { name: 'Import…' }).click();
    await (await choosing).setFiles(changed);
    const dialog = page.getByRole('alertdialog', { name: 'Import settings' });
    await expect(dialog).toContainText('Import the settings in ita-changed.json?');
    await dialog.getByRole('button', { name: 'Import', exact: true }).click();
    const report = page.getByRole('article', { name: 'Import report' }).or(section.locator('article').filter({ has: page.getByRole('heading', { name: 'Import report' }) })).first();
    await expect(report).toContainText(/Applied: \d+ settings\. Skipped: 1 setting\./);
    await expect(report.getByRole('list', { name: 'Skipped settings' })).toContainText('cot › itaUnknown: unknown to the installed version.');
    await expect(report.getByRole('list', { name: 'Warnings' })).toContainText(`plugin cot: the file is from version 0.0.1, this installation has ${COT_VERSION}`);
    expect((await look(server)), 'applied').toBe('signal');

    // An unsaved edit in another entry: Import is refused, and nothing is asked.
    await page.goto('/#settings/plugin/cot');
    const entry = page.getByRole('tabpanel', { name: /^Cursor on Target/ });
    const idle = entry.getByRole('spinbutton', { name: 'Idle timeout', exact: true }).or(entry.getByRole('textbox', { name: 'Idle timeout', exact: true })).first();
    await idle.fill('99');
    await page.evaluate(() => { location.hash = '#settings/transfer'; });
    await expect(section.getByRole('heading', { name: 'Export and import', level: 2 })).toBeVisible();
    await section.getByRole('button', { name: 'Import…' }).click();
    await expect(section.getByText('Save or discard the unsaved changes first.')).toBeVisible();
    await expect(page.getByRole('alertdialog', { name: 'Import settings' })).toHaveCount(0);
  });
});
