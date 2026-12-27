// Quick run: @release
// Quick run of this file alone, with the new release's zip and the previous release's (M12: the M11 release):
//   $env:EMC2_RELEASE_ZIP = '<the new release zip>'
//   $env:EMC2_RELEASE_ZIP_BEFORE = '<the previous release zip>'
//   node tests/integration/run.mjs --skip-build -- specs/release/upgrade-check.spec.ts
import { existsSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { isWindows } from '../../lib/processes.mjs';
import { freePort, logHolding, startRelease, unpack } from '../../lib/release';
import { makeTempFolder } from '../../lib/server.mjs';
import { installTestPlugin } from '../../lib/test-plugins.mjs';
import { addSettings, NEW_ZIP, OLD_ZIP, runUpgrade, tree, treeChanges, versionOf, ZIPS_MISSING } from '../../lib/upgrade';

// M12 T6 (MCA, 2026-12-12; ADR-0076, docs/architecture/upgrade.md; server/README.md "The upgrade tool"), without login:
// the upgrade tool's stops. A stop writes nothing into either folder but the report in the new logs/.
// - The dry run stops on a plugin whose stored settings would fall back to its defaults (a broken value in the old
//   data/ecore-config.json), both in --check and in the upgrade, and names the plugin.
// - --check runs while the old release runs; the upgrade then refuses. Once the old release is stopped the upgrade
//   runs; a second upgrade into the same new folder is refused (no longer freshly unpacked: .upgraded).
// - The old release started with -standalone on another port than its settings' is found by its process.
// - The old folder given with a backslash at its end, as the Tab key writes it (the owner's upgrade to M12 RC3; Windows),
//   also with a space in its path: --check and the upgrade run, and the new release has what the old one had.
// - The plugins' settings hook (D9/D10, CR-0069 parts 4 and 5, ADR-0076 point 4), through the ITA's test plugin
//   ita-settings-hook (fixtures/plugins), installed twice into the new release under other ids: the dry run stops on a
//   hook that throws or gives values the schema refuses, and names the plugin; a hook that brings the values across
//   passes. At the start the hook's values are stored with the new version (INFO line); a hook that throws keeps the
//   stored values and version and makes the plugin DEGRADED until an admin saves its settings (ERROR line); and a
//   manifest's new version calls the hook again with the stored version.

test.skip(ZIPS_MISSING !== undefined, ZIPS_MISSING ?? '');
test.describe.configure({ timeout: 600_000 });

const BROKEN = 'object-list';

/** Unpacks both releases, sets the old one's port, and fills it a little without login (a layer, one plugin setting). */
async function prepare(oldName = 'old'): Promise<{ base: string; oldFolder: string; newFolder: string; port: number }> {
  const base = makeTempFolder('t6-');
  const oldFolder = unpack(OLD_ZIP, join(base, oldName));
  const newFolder = unpack(NEW_ZIP, join(base, 'new'));
  test.info().annotations.push({ type: 'releases', description: `${versionOf(oldFolder)} to ${versionOf(newFolder)}` });
  const port = await freePort();
  addSettings(oldFolder, 'This computer only, on a port of the test\'s own', { 'server.port': String(port), 'server.address': '127.0.0.1' });
  const run = await startRelease(oldFolder, port, 'old-fill', ['-standalone']);
  try {
    const url = `http://127.0.0.1:${port}`;
    const live = await LiveClient.open(url);
    try {
      await live.subscribe();
      const layer = createLayer('ITA T6 check');
      expect((await live.change(layer)).outcome).toBe('applied');
      for (let i = 0; i < 3; i++) expect((await live.change(createSymbol(layer.entityId, i, { name: `T6 ${i + 1}` }))).outcome).toBe('applied');
    } finally {
      await live.close();
    }
    const current = (await (await fetch(`${url}/api/settings/plugins/${BROKEN}`)).json()).values;
    const r = await fetch(`${url}/api/settings/plugins/${BROKEN}`, { method: 'PUT', headers: { 'Content-Type': 'application/json', Origin: url }, body: JSON.stringify({ ...current, pageSize: 200 }) });
    expect(r.status, `${BROKEN}'s settings`).toBe(200);
    const doc = await fetch(`${url}/api/user-documents/core/ita-t6-local`, { method: 'PUT', headers: { 'Content-Type': 'application/json', Origin: url }, body: JSON.stringify({ from: 'the local user', n: 1 }) });
    expect(doc.status, 'the local user\'s setting').toBe(204);
    // The picture is written every 250 ms, and on Windows stop() kills the release: wait until its objects are on disk.
    const journal = join(oldFolder, 'data', 'journal.jsonl');
    await expect.poll(() => existsSync(journal) && readFileSync(journal, 'utf8').includes('"T6 3"'), { message: 'the old release\'s journal holds the last object' }).toBe(true);
  } finally {
    await run.stop();
  }
  return { base, oldFolder, newFolder, port };
}

const NOTHING = { added: [], removed: [], changed: [] };
const REPORT_ONLY = { added: [expect.stringMatching(/^logs\/upgrade-\d{8}-\d{6}\.log$/)], removed: [], changed: [] };

test('the dry run stops on a plugin setting that would fall back to its defaults: --check and the upgrade exit 1, name the plugin and write nothing but the report; the old folder unchanged (M12 T6, ADR-0076 point 2)', async () => {
  const { base, oldFolder, newFolder } = await prepare();
  // A value of the wrong type in the old configuration: the new release's start would give the plugin its defaults.
  const configFile = join(oldFolder, 'data', 'ecore-config.json');
  const config = JSON.parse(readFileSync(configFile, 'utf8'));
  expect(config.pluginSettings?.[BROKEN]?.pageSize, `${BROKEN}'s stored setting`).toBe(200);
  config.pluginSettings[BROKEN].pageSize = 'two hundred';
  writeFileSync(configFile, JSON.stringify(config));
  const oldTree = tree(oldFolder);

  for (const [name, args] of [['check', ['--check']], ['upgrade', []]] as const) {
    const fresh = tree(newFolder);
    const run = await runUpgrade(newFolder, oldFolder, [...args], name);
    expect(run.code, `${name}: exit 1 on the finding: ${run.output}`).toBe(1);
    expect(run.output, `${name} names the plugin`).toContain(BROKEN);
    expect(run.report ?? '', `${name}'s report names the plugin`).toContain(BROKEN);
    expect(treeChanges(fresh, tree(newFolder)), `${name}: nothing written in the new folder but the report`).toEqual(REPORT_ONLY);
    expect(treeChanges(oldTree, tree(oldFolder)), `${name}: the old folder unchanged`).toEqual(NOTHING);
  }
  rmSync(base, { recursive: true, force: true });
});

test('the old release running: --check runs and writes nothing, the upgrade is refused and writes nothing; stopped, the upgrade runs (M12 T6, ADR-0076 point 2)', async () => {
  const { base, oldFolder, newFolder, port } = await prepare();
  // Without login, on the port its settings name (the tool looks for an M11 there).
  const run = await startRelease(oldFolder, port, 'old-running', ['-standalone']);
  const whileRunning = tree(oldFolder);
  try {
    const fresh = tree(newFolder);
    const check = await runUpgrade(newFolder, oldFolder, ['--check'], 'check-running');
    expect(check.code, `--check while the old release runs: ${check.output}`).toBe(0);
    expect(treeChanges(fresh, tree(newFolder)), '--check: only its report').toEqual(REPORT_ONLY);
    const refused = tree(newFolder);
    const upgrade = await runUpgrade(newFolder, oldFolder, [], 'upgrade-running');
    expect(upgrade.code, `the upgrade while the old release runs: ${upgrade.output}`).toBe(1);
    expect(treeChanges(refused, tree(newFolder)), 'the refused upgrade: only its report').toEqual(REPORT_ONLY);
    expect(treeChanges(whileRunning, tree(oldFolder)).changed.filter((p) => !p.startsWith('logs/') && !p.startsWith('data/')), 'the old folder: nothing but its own logs and data changed').toEqual([]);
  } finally {
    await run.stop();
  }
  const upgrade = await runUpgrade(newFolder, oldFolder, [], 'upgrade');
  expect(upgrade.code, `the upgrade once stopped: ${upgrade.output}`).toBe(0);
  rmSync(base, { recursive: true, force: true });
});

test('a second upgrade into a folder already upgraded (not started yet) is refused and writes nothing but its report (M12 T6, ADR-0076 point 2: "the new folder is freshly unpacked")', async () => {
  // The ITA's and the UDA's finding (T6, 2026-12-12), fixed by the CDA (cda/m12-upgrade-links): before the first copy
  // the tool writes .upgraded into the new folder, and a second run refuses on it, so the first copy is never put
  // aside as data-shipped/.
  const { base, oldFolder, newFolder } = await prepare();
  const upgrade = await runUpgrade(newFolder, oldFolder, [], 'upgrade');
  expect(upgrade.code, `the first upgrade: ${upgrade.output}`).toBe(0);
  expect(existsSync(join(newFolder, '.upgraded')), 'the first upgrade marks the new folder').toBe(true);
  const done = tree(newFolder);
  const again = await runUpgrade(newFolder, oldFolder, [], 'upgrade-again');
  expect(again.code, `a second upgrade into the same folder: ${again.output}`).toBe(1);
  expect(again.output, 'the refusal says why').toMatch(/not freshly unpacked/);
  expect(treeChanges(done, tree(newFolder)), 'the refused second upgrade: only its report').toEqual(REPORT_ONLY);
  expect(existsSync(join(newFolder, 'data-shipped')), 'no data-shipped/ from a second copy').toBe(false);
  rmSync(base, { recursive: true, force: true });
});

test('the old release running with -standalone on a port other than its settings\' is found by its process: the upgrade is refused and writes nothing; stopped, it runs (M12 T6, the UDA\'s finding, ADR-0076 point 2)', async () => {
  const { base, oldFolder, newFolder, port } = await prepare();
  // start.bat -standalone <other port>: nothing listens on the port the old settings name, so only the process tells.
  const other = await freePort();
  expect(other, 'another port than the settings\'').not.toBe(port);
  const run = await startRelease(oldFolder, other, 'old-other-port', ['-standalone']);
  try {
    const refused = tree(newFolder);
    const upgrade = await runUpgrade(newFolder, oldFolder, [], 'upgrade-other-port');
    expect(upgrade.code, `the upgrade while the old release runs on port ${other}: ${upgrade.output}`).toBe(1);
    expect(upgrade.output, 'the refusal names the process').toMatch(/A process runs from the old folder/);
    expect(treeChanges(refused, tree(newFolder)), 'the refused upgrade: only its report').toEqual(REPORT_ONLY);
  } finally {
    await run.stop();
  }
  const upgrade = await runUpgrade(newFolder, oldFolder, [], 'upgrade');
  expect(upgrade.code, `the upgrade once stopped: ${upgrade.output}`).toBe(0);
  rmSync(base, { recursive: true, force: true });
});

for (const [oldName, where] of [['old', 'a path without a space'], ['old emcc', 'a space in its path']] as const) {
  test(`the old folder given with a backslash at its end, ${where}: --check from PowerShell writes nothing but its report, the upgrade from cmd runs, the old folder stays as it was, and the new release has its layer, objects, plugin setting and user setting (owner, 2026-12-26)`, async () => {
    test.skip(!isWindows, 'upgrade.bat is for Windows');
    const { base, oldFolder, newFolder, port } = await prepare(oldName);
    const oldTree = tree(oldFolder);
    const fresh = tree(newFolder);
    const given = `${oldFolder}\\`;
    const check = await runUpgrade(newFolder, given, ['--check'], 'check-backslash', 'powershell');
    expect(check.code, `--check ${given}: ${check.output}`).toBe(0);
    expect(treeChanges(fresh, tree(newFolder)), '--check: only its report').toEqual(REPORT_ONLY);
    const upgrade = await runUpgrade(newFolder, given, [], 'upgrade-backslash', 'cmd');
    expect(upgrade.code, `the upgrade from ${given}: ${upgrade.output}`).toBe(0);
    expect(treeChanges(oldTree, tree(oldFolder)), 'the old folder unchanged').toEqual(NOTHING);

    const run = await startRelease(newFolder, port, 'new-after-backslash', ['-standalone']);
    try {
      const url = `http://127.0.0.1:${port}`;
      const live = await LiveClient.open(url);
      try {
        const { layers, objects } = await live.subscribe();
        const layer = (layers as Array<{ id: string; name: string }>).find((l) => l.name === 'ITA T6 check');
        expect(layer, 'its layer').toBeDefined();
        expect((objects as Array<{ layerId: string; properties?: { name?: string } }>).filter((o) => o.layerId === layer!.id).map((o) => o.properties?.name).sort(), 'its objects').toEqual(['T6 1', 'T6 2', 'T6 3']);
      } finally {
        await live.close();
      }
      expect((await (await fetch(`${url}/api/settings/plugins/${BROKEN}`)).json()).values.pageSize, `${BROKEN}'s setting`).toBe(200);
      expect(await (await fetch(`${url}/api/user-documents/core/ita-t6-local`)).json(), 'the user\'s setting').toEqual({ from: 'the local user', n: 1 });
    } finally {
      await run.stop();
    }
    const log = readFileSync(join(newFolder, 'logs', 'emcc.log'), 'utf8').split(/\r?\n/).filter((l) => / (WARN|ERROR) /.test(l));
    test.info().annotations.push({ type: 'the new release\'s warnings and errors', description: log.join(' | ') || 'none' });
    rmSync(base, { recursive: true, force: true });
  });
}

test('the plugins\' settings hook (D9/D10, CR-0069 parts 4 and 5, ADR-0076 point 4): the dry run stops on a hook that throws or gives values the schema refuses; at the start a hook\'s values are stored with the new version, a failing hook keeps the stored values and makes the plugin DEGRADED until a save, and a new manifest version calls it again', async () => {
  const { base, oldFolder, newFolder, port } = await prepare();
  const UP = 'ita-hook-up';
  const FAIL = 'ita-hook-fail';
  const readConfig = (folder: string) => JSON.parse(readFileSync(join(folder, 'data', 'ecore-config.json'), 'utf8'));
  const writeConfig = (folder: string, config: unknown) => writeFileSync(join(folder, 'data', 'ecore-config.json'), JSON.stringify(config));
  /** Stored as an M11 stores them: values without a version (pluginSettingsVersions came with M12). */
  const storeOld = (folder: string, id: string, values: Record<string, unknown> | null) => {
    const config = readConfig(folder);
    if (values === null) delete config.pluginSettings[id];
    else config.pluginSettings[id] = values;
    if (config.pluginSettingsVersions) delete config.pluginSettingsVersions[id];
    writeConfig(folder, config);
  };
  const note = (type: string, description: string) => {
    test.info().annotations.push({ type, description });
    console.log(`${type}: ${description}`);
  };
  for (const id of [UP, FAIL]) installTestPlugin(join(newFolder, 'plugins'), 'ita-settings-hook', { as: id });

  // The dry run: a hook that throws, then one whose values the schema refuses, each a finding naming the plugin.
  storeOld(oldFolder, UP, { mode: 'up', name: 'old' });
  for (const [mode, why] of [['throw', /ITA hook refuses on purpose/], ['bad', /mode|not-a-mode|schema/i]] as const) {
    storeOld(oldFolder, FAIL, { mode, name: 'old' });
    const fresh = tree(newFolder);
    const check = await runUpgrade(newFolder, oldFolder, ['--check'], `check-hook-${mode}`);
    note(`--check, the hook ${mode}`, (check.report ?? check.output).split(/\r?\n/).filter((l) => /hook|ita-hook/i.test(l)).join(' | '));
    expect(check.code, `--check with ${FAIL}'s hook ${mode}: ${check.output}`).toBe(1);
    expect(check.output, `the finding names ${FAIL}'s hook`).toMatch(new RegExp(`settings hook of plugin\\W+${FAIL}\\W+failed`));
    expect(check.output, 'and says why').toMatch(why);
    expect(treeChanges(fresh, tree(newFolder)), '--check: only its report').toEqual(REPORT_ONLY);
  }

  // Without the failing plugin's settings the dry run passes, names the hook that brings the values across, and the
  // upgrade runs.
  storeOld(oldFolder, FAIL, null);
  const check = await runUpgrade(newFolder, oldFolder, ['--check'], 'check-hook-up');
  note('--check, the hook up', (check.report ?? check.output).split(/\r?\n/).filter((l) => /hook|ita-hook/i.test(l)).join(' | '));
  expect(check.code, `--check with ${UP}'s hook alone: ${check.output}`).toBe(0);
  expect(check.report ?? check.output, `the report names ${UP}`).toContain(UP);
  const upgrade = await runUpgrade(newFolder, oldFolder, [], 'upgrade-hook');
  expect(upgrade.code, `the upgrade: ${upgrade.output}`).toBe(0);

  const log = join(newFolder, 'logs', 'emcc.log');
  const url = `http://127.0.0.1:${port}`;
  const settings = async (id: string) => (await (await fetch(`${url}/api/settings/plugins/${id}`)).json()).values;
  const status = async (id: string) => ((await (await fetch(`${url}/api/plugins`)).json()) as Array<{ id: string; status: { state: string; detail: string } }>).find((p) => p.id === id)?.status;
  const count = (text: string, what: RegExp) => text.split(/\r?\n/).filter((l) => what.test(l)).length;
  const upgraded = new RegExp(`settings of ${UP} upgraded from`);

  // 1. The first start: the hook's values stored with the manifest's version.
  let run = await startRelease(newFolder, port, 'new-hook-1', ['-standalone']);
  try {
    await logHolding(log, new RegExp(`INFO.*settings of ${UP} upgraded from an earlier release to 1\\.0\\.0`));
    expect(await settings(UP), `${UP}'s settings: the hook's`).toEqual({ mode: 'up', name: 'old-upgraded', from: 'none' });
    expect((await status(UP))?.state, `${UP} runs`).toMatch(/^ok$/i);
  } finally {
    await run.stop();
  }
  expect(readConfig(newFolder).pluginSettingsVersions?.[UP], `${UP}'s version stored`).toBe('1.0.0');

  // 2. A plugin whose hook throws (its settings as an earlier release stored them): ERROR, DEGRADED, the stored values
  //    and version kept; an admin's save clears it. The first plugin's hook is not called again.
  storeOld(newFolder, FAIL, { mode: 'throw', name: 'old' });
  run = await startRelease(newFolder, port, 'new-hook-2', ['-standalone']);
  try {
    const text = await logHolding(log, new RegExp(`ERROR.*settings hook of ${FAIL} failed: .*ITA hook refuses on purpose`));
    expect(count(text, upgraded), `${UP}'s hook called once only: its version matches`).toBe(1);
    const failed = await status(FAIL);
    note(`${FAIL}'s status`, JSON.stringify(failed));
    expect(failed?.state, `${FAIL} DEGRADED`).toMatch(/^degraded$/i);
    expect(failed?.detail, 'the status says why and with which settings').toMatch(/settings hook failed: .*ITA hook refuses on purpose.*; started with its stored settings/);
    expect(await settings(FAIL), 'the stored values kept').toEqual({ mode: 'throw', name: 'old' });
    const config = readConfig(newFolder);
    expect(config.pluginSettings[FAIL], 'kept in the file').toEqual({ mode: 'throw', name: 'old' });
    expect(config.pluginSettingsVersions?.[FAIL], 'no version stored for it').toBeUndefined();
    const saved = await fetch(`${url}/api/settings/plugins/${FAIL}`, { method: 'PUT', headers: { 'Content-Type': 'application/json', Origin: url }, body: JSON.stringify({ mode: 'up', name: 'saved' }) });
    expect(saved.status, 'the admin\'s save').toBe(200);
    await expect.poll(async () => (await status(FAIL))?.state, { message: 'the save clears DEGRADED' }).toMatch(/^ok$/i);
  } finally {
    await run.stop();
  }
  expect(readConfig(newFolder).pluginSettingsVersions?.[FAIL], 'the save stores the version').toBe('1.0.0');

  // 3. A new version of the first plugin: its hook gets the stored version.
  const manifestFile = join(newFolder, 'plugins', UP, 'plugin.json');
  writeFileSync(manifestFile, JSON.stringify({ ...JSON.parse(readFileSync(manifestFile, 'utf8')), version: '1.1.0' }, null, 2));
  run = await startRelease(newFolder, port, 'new-hook-3', ['-standalone']);
  try {
    await logHolding(log, new RegExp(`INFO.*settings of ${UP} upgraded from 1\\.0\\.0 to 1\\.1\\.0`));
    expect(await settings(UP), `${UP}'s settings: the hook's again, from 1.0.0`).toEqual({ mode: 'up', name: 'old-upgraded-upgraded', from: '1.0.0' });
    expect(await settings(FAIL), `${FAIL}'s saved settings, no hook (its version matches)`).toEqual({ mode: 'up', name: 'saved' });
  } finally {
    await run.stop();
  }
  expect(readConfig(newFolder).pluginSettingsVersions?.[UP], 'the new version stored').toBe('1.1.0');
  rmSync(base, { recursive: true, force: true });
});
