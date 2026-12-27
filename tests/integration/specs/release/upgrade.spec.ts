// Quick run: @release @login
// Quick run of this file alone, with the new release's zip and the previous release's (M12: the M11 release), the ESA's
// Keycloak, test CA and, for the PostgreSQL test, PostgreSQL E1:
//   $env:EMC2_RELEASE_ZIP = '<the new release zip>'
//   $env:EMC2_RELEASE_ZIP_BEFORE = '<the previous release zip>'
//   node tests/integration/run.mjs --skip-build -- specs/release/upgrade.spec.ts
import { existsSync, readFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type Browser, type BrowserContext } from '@playwright/test';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { fillLoginForm, isLoginPage, useTestRealm } from '../../lib/login';
import { expectStatus } from '../../lib/m0';
import { dayPartition, dropSchema, makeDayPartition, newSchema, postgresCredentials, postgresCredentialsFile, reachable, sql, utcDay } from '../../lib/postgres.mjs';
import { freePort, startRelease, unpack, type Run } from '../../lib/release';
import { makeTempFolder } from '../../lib/server.mjs';
import { testCaMissing, writeHttpsSettings } from '../../lib/test-ca.mjs';
import { addSettings, changedValues, containedIn, credentialsAcl, LISTS, narrowCredentials, NEW_ZIP, OLD_ZIP, removeSecrets, runUpgrade, tree, treeChanges, versionOf, writeCredential, ZIPS_MISSING } from '../../lib/upgrade';

// M12 T6 (MCA, 2026-12-12; ADR-0076; docs/architecture/upgrade.md; server/README.md "The upgrade tool"; the readme's
// "Upgrading from the previous release"): the upgrade from the previous release (EMC2_RELEASE_ZIP_BEFORE) to the new one
// (EMC2_RELEASE_ZIP), as an admin does it, once with the picture in the file store and once in PostgreSQL (E1).
// 1. The old release is unpacked and filled without login: a layer with symbols, every plugin's settings changed from
//    its defaults (each scalar it can change; a disabled link or server for the list-only plugins), the default look,
//    a document of the local user.
// 2. Then set up as an installation: its port and loopback in settings/emcc.properties, HTTPS with the test CA's
//    certificate, the login at a test realm with its client secret in settings/credentials/, the credentials folder
//    narrowed to this account. Started so, an admin logs in and writes a document of their own.
// 3. With the old release stopped: upgrade --check writes nothing but its report; the upgrade copies, and the old
//    folder is unchanged byte for byte. The new data/ equals the old one without cache/; the credentials are the same
//    files with the same access list; emcc.properties is the admin's file with only commented lines added, and
//    emc2.history.thinning.enabled=false (from M11). With PostgreSQL the upgrade asks for a pg_dump backup (schema
//    step 2): without --backup-done and no console it stops and writes only its report; with it, it runs.
// 4. The new release starts from its settings, over HTTPS with login: the admin logs in; the picture, the documents,
//    the default look and every plugin's settings are the old ones (none fallen back to defaults; values the new
//    release adds are allowed); its log names no plugin whose settings fell back. A symbol is added.
// 5. The way back: the new release stopped, the old folder starts again as it was set up, with its picture and
//    settings. With the file store the symbol added after the upgrade is not there; with PostgreSQL both releases read
//    the same schema, and after schema step 2 the old release refuses it at start-up, naming the schema version
//    (upgrade.md point 6: restore the pg_dump backup first; the admin's step, not the test's).
// With PostgreSQL, between 4 and 5 (M12 T2): thinning stays off after the upgrade from M11 (AUU), the night's run
//    started on a day made old.
// The plugins' settings hook (D9/D10) is not here yet: upgrade-check.spec.ts marks its test as waiting.

test.skip(ZIPS_MISSING !== undefined, ZIPS_MISSING ?? '');
test.skip(testCaMissing() !== undefined, testCaMissing() ?? '');
test.describe.configure({ timeout: 900_000 });

const realm = useTestRealm();

type Picture = { layers: Array<{ id: string }>; objects: Array<{ id: string }> };
type Filled = { picture: Picture; settings: Record<string, Record<string, unknown>>; changed: Record<string, string[]>; look: string; plugins: string[] };

function note(type: string, description: string) {
  test.info().annotations.push({ type, description });
  console.log(`${type}: ${description}`);
}

async function json(r: Response, what: string): Promise<any> {
  const text = await r.text();
  expect(r.status, `${what}: ${text.slice(0, 300)}`).toBe(200);
  return JSON.parse(text);
}

/** The picture without its sequence numbers, on a connection of its own: layers and objects by id. */
async function pictureOf(base: string, headers?: Record<string, string>): Promise<Picture> {
  const live = await LiveClient.open(base, headers === undefined ? {} : { headers });
  try {
    const s = await live.subscribe();
    const byId = (a: Array<{ id: string }>) => [...a].sort((x, y) => x.id.localeCompare(y.id));
    return { layers: byId(s.layers), objects: byId(s.objects) };
  } finally {
    await live.close();
  }
}

/** Every element of `old` is in `now` with the same id and at least the same members. */
function expectPictureKept(old: Picture, now: Picture, what: string) {
  for (const kind of ['layers', 'objects'] as const) {
    const ids = now[kind].map((e) => e.id);
    expect(old[kind].map((e) => e.id).filter((id) => !ids.includes(id)), `${what}: ${kind} missing`).toEqual([]);
    const differ = old[kind].filter((e) => !containedIn(e, now[kind].find((n) => n.id === e.id))).map((e) => e.id);
    expect(differ, `${what}: ${kind} not as before`).toEqual([]);
  }
}

/** Step 1: the old release filled without login, on its settings' port. */
async function fill(run: Run): Promise<Filled> {
  const base = `http://127.0.0.1:${run.port}`;
  const headers = { 'Content-Type': 'application/json', Origin: base };
  const live = await LiveClient.open(base);
  try {
    await live.subscribe();
    const layer = createLayer('ITA T6 upgrade');
    expect((await live.change(layer)).outcome, 'the layer').toBe('applied');
    for (let i = 0; i < 3; i++) expect((await live.change(createSymbol(layer.entityId, i, { name: `T6 ${i + 1}` }))).outcome, `symbol ${i + 1}`).toBe('applied');

    const plugins = ((await json(await fetch(`${base}/api/plugins`), 'GET /api/plugins')) as Array<{ id: string }>).map((p) => p.id).sort();
    const settings: Record<string, Record<string, unknown>> = {};
    const changed: Record<string, string[]> = {};
    for (const id of plugins) {
      const current = await json(await fetch(`${base}/api/settings/plugins/${id}`), `GET settings of ${id}`);
      if (current.schema === null) continue;
      const put = (values: Record<string, unknown>) => fetch(`${base}/api/settings/plugins/${id}`, { method: 'PUT', headers, body: JSON.stringify(values) });
      if (LISTS[id] !== undefined) {
        const r = await put({ ...current.values, ...LISTS[id] });
        expect(r.status, `${id}: its list: ${await r.clone().text()}`).toBe(200);
        changed[id] = Object.keys(LISTS[id]);
      } else {
        const all = changedValues(current.schema, current.values);
        if ((await put(all.values)).status === 200) changed[id] = all.keys;
        else {
          // One key at a time: the keys the schema takes alone.
          changed[id] = [];
          let values = current.values;
          for (const key of all.keys) {
            const next = { ...values, [key]: all.values[key] };
            if ((await put(next)).status === 200) {
              values = next;
              changed[id].push(key);
            }
          }
        }
      }
      settings[id] = (await json(await fetch(`${base}/api/settings/plugins/${id}`), `GET settings of ${id}`)).values;
    }
    note('settings changed', Object.entries(changed).map(([id, keys]) => `${id}: ${keys.join(',')}`).join('; '));
    expect(Object.entries(changed).filter(([, keys]) => keys.length === 0).map(([id]) => id), 'every plugin with settings has a value off its defaults').toEqual([]);

    const r = await fetch(`${base}/api/settings/general`, { method: 'PUT', headers, body: JSON.stringify({ defaultLook: 'chart-room' }) });
    expect(r.status, `the default look: ${await r.clone().text()}`).toBe(200);
    const look = (await json(await fetch(`${base}/api/config`), 'GET /api/config')).defaultLook;
    const doc = await fetch(`${base}/api/user-documents/core/ita-t6-local`, { method: 'PUT', headers, body: JSON.stringify({ from: 'the local user', n: 1 }) });
    expect(doc.status, 'the local user\'s document').toBe(204);
    return { picture: await pictureOf(base), settings, changed, look, plugins };
  } finally {
    await live.close();
  }
}

/** A browser logged in as the realm's admin at the release; the live picture connected. */
async function logIn(browser: Browser, base: string): Promise<{ context: BrowserContext; cookie: string }> {
  const context = await browser.newContext({ baseURL: base, serviceWorkers: 'block', ignoreHTTPSErrors: true });
  const page = await context.newPage();
  await page.goto('/');
  await expect.poll(() => isLoginPage(page, realm()), { message: `Keycloak's login page, not ${page.url()}`, timeout: 60_000 }).toBe(true);
  await fillLoginForm(page, realm(), 'admin');
  await page.waitForURL((url) => url.href.startsWith(base));
  await expectStatus(page, 'Live picture', 'Live picture: connected', 60_000);
  await expect(page.getByRole('status', { name: 'Login', includeHidden: true })).toHaveText('Logged in as ita-admin');
  const cookie = (await context.cookies(base)).map((c) => `${c.name}=${c.value}`).join('; ');
  return { context, cookie };
}

function api(base: string, cookie: string) {
  return (path: string, init: RequestInit = {}) =>
    fetch(`${base}${path}`, { ...init, redirect: 'manual', headers: { 'Content-Type': 'application/json', Origin: base, Cookie: cookie, ...(init.headers as Record<string, string>) } });
}

/** What a release holds after its admin logged in: the picture, the admin's document, every plugin's settings, the look. */
async function readBack(base: string, cookie: string, plugins: string[]) {
  const call = api(base, cookie);
  const picture = await pictureOf(base, { Cookie: cookie, Origin: base });
  const settings: Record<string, Record<string, unknown>> = {};
  for (const id of plugins) {
    const r = await call(`/api/settings/plugins/${id}`);
    if (r.status === 404) continue;
    const body = await json(r, `GET settings of ${id}`);
    if (body.schema !== null) settings[id] = body.values;
  }
  const doc = await call('/api/user-documents/core/ita-t6');
  const look = (await json(await call('/api/config'), 'GET /api/config')).defaultLook;
  return { picture, settings, doc: doc.status === 200 ? await doc.json() : { status: doc.status }, look };
}

async function upgradeTest(browser: Browser, store: 'files' | 'postgresql') {
  const base = makeTempFolder('t6-');
  const oldFolder = unpack(OLD_ZIP, join(base, 'old'));
  const newFolder = unpack(NEW_ZIP, join(base, 'new'));
  note('releases', `${versionOf(oldFolder)} to ${versionOf(newFolder)}`);
  const port = await freePort();
  const url = `https://127.0.0.1:${port}`;
  let schema: string | undefined;
  let ok = false;
  try {
    addSettings(oldFolder, 'This computer only, on a port of the test\'s own', { 'server.port': String(port), 'server.address': '127.0.0.1' });
    if (store === 'postgresql') {
      schema = newSchema();
      const c = postgresCredentials();
      addSettings(oldFolder, 'The picture in PostgreSQL E1, in a schema of the test\'s own', {
        'emc2.picture.store': 'postgresql',
        'emc2.picture.postgresql.host': c.host,
        'emc2.picture.postgresql.port': String(c.port),
        'emc2.picture.postgresql.database': c.database,
        'emc2.picture.postgresql.user': c.user,
        'emc2.picture.postgresql.schema': schema,
      });
      writeCredential(oldFolder, 'postgresql.properties', 'emc2.picture.postgresql.password', c.password);
      note('schema', schema);
    }

    // 1. Filled without login.
    let filled: Filled | undefined;
    const filling = await startRelease(oldFolder, port, 'old-fill', ['-standalone']);
    try {
      filled = await fill(filling);
    } finally {
      await filling.stop();
    }
    note('old picture', `${filled.picture.layers.length} layers, ${filled.picture.objects.length} objects`);

    // 2. Set up with HTTPS and login; the admin logs in and writes a document.
    writeHttpsSettings(oldFolder, 'emcc-server', 'pkcs12');
    addSettings(oldFolder, 'The login at the ITA\'s test realm', { 'emc2.login.mode': 'oidc', 'emc2.login.oidc.issuer-uri': realm().issuer });
    writeCredential(oldFolder, 'login.properties', 'emc2.login.oidc.client-secret', realm().clientSecret);
    narrowCredentials(oldFolder);
    await realm().pointAt(url);
    const old = await startRelease(oldFolder, port, 'old-login', [], { https: true, portArg: false });
    let oldBack;
    try {
      const { context, cookie } = await logIn(browser, url);
      const put = await api(url, cookie)('/api/user-documents/core/ita-t6', { method: 'PUT', body: JSON.stringify({ from: 'ita-admin on the old release', n: 2 }) });
      expect(put.status, 'the admin\'s document').toBe(204);
      oldBack = await readBack(url, cookie, filled.plugins);
      await context.close();
    } finally {
      await old.stop();
    }
    expectPictureKept(filled.picture, oldBack.picture, 'the old release with login');

    // 3. --check, then the upgrade.
    const oldTree = tree(oldFolder);
    const freshNew = tree(newFolder);
    const oldAcl = credentialsAcl(oldFolder);
    const check = await runUpgrade(newFolder, oldFolder, ['--check'], 'check');
    expect(check.code, `upgrade --check: ${check.output}`).toBe(0);
    expect(check.output, 'the check says it wrote nothing').toContain('Nothing was written');
    const afterCheck = treeChanges(freshNew, tree(newFolder));
    expect(afterCheck, '--check wrote only its report').toEqual({ added: [expect.stringMatching(/^logs\/upgrade-\d{8}-\d{6}\.log$/)], removed: [], changed: [] });
    expect(treeChanges(oldTree, tree(oldFolder)), 'the old folder after --check').toEqual({ added: [], removed: [], changed: [] });
    if (store === 'postgresql') {
      // Schema step 2 (cda/history-partition-utc, owner AUZ B): the upgrade from M11 asks for a pg_dump backup first.
      expect(check.output, '--check says the upgrade will ask for a backup').toContain('the upgrade asks for a backup with pg_dump');
      const refusedFrom = tree(newFolder);
      const refused = await runUpgrade(newFolder, oldFolder, [], 'upgrade-no-backup');
      expect(refused.code, `the upgrade without --backup-done (no console to answer): ${refused.output}`).toBe(1);
      expect(refused.output, 'it says how to go on').toContain('--backup-done');
      expect(treeChanges(refusedFrom, tree(newFolder)), 'the refused upgrade wrote only its report').toEqual({ added: [expect.stringMatching(/^logs\/upgrade-\d{8}-\d{6}\.log$/)], removed: [], changed: [] });
      expect(treeChanges(oldTree, tree(oldFolder)), 'the old folder after the refused upgrade').toEqual({ added: [], removed: [], changed: [] });
    }

    const upgrade = await runUpgrade(newFolder, oldFolder, store === 'postgresql' ? ['--backup-done'] : [], 'upgrade');
    if (store === 'postgresql') expect(upgrade.output, 'the backup confirmed').toContain('backup with pg_dump is confirmed');
    expect(upgrade.code, `upgrade: ${upgrade.output}`).toBe(0);
    expect(upgrade.report, 'the report in the new logs/').not.toBeNull();
    expect(treeChanges(oldTree, tree(oldFolder)), 'the old folder after the upgrade, byte for byte').toEqual({ added: [], removed: [], changed: [] });
    const notCopied = (p: string) => p.startsWith('cache/') || p === 'emcc.lock';
    expect(treeChanges(tree(join(oldFolder, 'data'), notCopied), tree(join(newFolder, 'data'))), 'the new data/: the old one without cache/').toEqual({ added: [], removed: [], changed: [] });
    expect(tree(join(newFolder, 'settings', 'credentials')), 'the credentials, file for file').toEqual(tree(join(oldFolder, 'settings', 'credentials')));
    expect(credentialsAcl(newFolder), 'the credentials\' access lists').toEqual(oldAcl);
    const oldProps = readFileSync(join(oldFolder, 'settings', 'emcc.properties'), 'utf8');
    const newProps = readFileSync(join(newFolder, 'settings', 'emcc.properties'), 'utf8');
    expect(newProps.startsWith(oldProps), 'emcc.properties: the admin\'s file, byte for byte, first').toBe(true);
    const added = newProps.slice(oldProps.length).split(/\r?\n/);
    // From M11 one setting comes set, not commented (owner, 2026-12-12, ADR-0076 point 3 amended): thinning stays off.
    expect(added.filter((l) => l.trim() !== '' && !l.trimStart().startsWith('#')), 'emcc.properties: only comments, and thinning off').toEqual(['emc2.history.thinning.enabled=false']);
    note('emcc.properties', `${added.length} lines added; ${added.filter((l) => /^#\s*[a-z][\w.[\]-]*=/.test(l)).length} commented keys`);

    // 4. The new release, from its settings, over HTTPS with login.
    const now = await startRelease(newFolder, port, 'new-login', [], { https: true, portArg: false });
    let newBack;
    try {
      const { context, cookie } = await logIn(browser, url);
      newBack = await readBack(url, cookie, filled.plugins);
      const live = await LiveClient.open(url, { headers: { Cookie: cookie, Origin: url } });
      try {
        await live.subscribe();
        const after = createSymbol(filled.picture.layers.find((l) => (l as { name?: string }).name === 'ITA T6 upgrade')!.id, 9, { name: 'T6 after the upgrade' });
        expect((await live.change(after)).outcome, 'a symbol after the upgrade').toBe('applied');
      } finally {
        await live.close();
      }
      await context.close();
    } finally {
      await now.stop();
    }
    expectPictureKept(filled.picture, newBack.picture, 'the new release');
    expect(newBack.doc, 'the admin\'s document').toEqual({ from: 'ita-admin on the old release', n: 2 });
    expect(newBack.look, 'the default look').toBe(filled.look);
    const fellBack = Object.keys(filled.settings).filter((id) => !containedIn(filled!.settings[id], newBack.settings[id]));
    for (const id of fellBack) note(`settings of ${id}`, `old ${JSON.stringify(filled.settings[id])}; new ${JSON.stringify(newBack.settings[id])}`);
    expect(fellBack, 'plugins whose settings are not the old ones').toEqual([]);
    const newLog = join(newFolder, 'logs', 'emcc.log');
    const logText = existsSync(newLog) ? readFileSync(newLog, 'utf8') : '';
    expect(logText.split(/\r?\n/).filter((l) => /do not match its settings schema|gets its defaults/.test(l)), 'the new log: no plugin\'s settings fell back').toEqual([]);

    // 4b. M12 T2 (AUU): after the upgrade from M11, thinning stays off. A day made old (the picture's events copied
    // three days back) and the night's run started at once: the run makes the days ahead (a partition the test dropped
    // comes back, the barrier) and thins nothing; with thinning on the day would get its record row even with nothing
    // to remove (server/docs/history-thinning.md section 2).
    if (store === 'postgresql') {
      const todayUtc = utcDay(Date.now());
      const oldDay = utcDay(Date.now() - 3 * 86_400_000);
      const ahead = utcDay(Date.now() + 7 * 86_400_000);
      makeDayPartition(schema!, oldDay);
      sql(`insert into ${schema}.events (seq, at, entity, op, id, version, move_only, meta, state) select seq, at - interval '3 days', entity, op, id, version, move_only, meta, state from ${schema}.events where at >= '${todayUtc}T00:00:00Z'`);
      const fingerprint = () => sql(`select count(*), md5(string_agg(seq::text || ' ' || at::text, ',' order by seq, at)) from ${dayPartition(schema!, oldDay)}`)[0];
      const oldDayBefore = fingerprint();
      expect(Number(oldDayBefore[0]), 'a day made old').toBeGreaterThan(0);
      const clock = new Date();
      addSettings(newFolder, 'M12 T2: the night\'s run now', { 'emc2.history.thinning.at': `${String(clock.getHours()).padStart(2, '0')}:${String(clock.getMinutes()).padStart(2, '0')}` });
      const offRun = await startRelease(newFolder, port, 'new-thinning-off', [], { https: true, portArg: false });
      try {
        // The history worker's first tick is 30 s after the start (Owner.every): the partition is dropped before it.
        sql(`drop table ${dayPartition(schema!, ahead)}`);
        const newLogFile = join(newFolder, 'logs', 'emcc.log');
        await expect.poll(() => readFileSync(newLogFile, 'utf8').includes('The event table\'s days ahead: 1 made'), { timeout: 90_000, intervals: [1_000], message: 'the night\'s run: the days ahead made' }).toBe(true);
        const { context, cookie } = await logIn(browser, url);
        const monitorAnswer = await api(url, cookie)('/api/monitor');
        expect(monitorAnswer.status, 'GET /api/monitor as the admin').toBe(200);
        const history = (await monitorAnswer.json()).core.history;
        await context.close();
        note('thinning after the upgrade', JSON.stringify(history));
        expect(history.state, 'the Monitor: thinning off').toBe('off');
        expect(readFileSync(newLogFile, 'utf8'), 'the log: thinning off').toContain('Thinning out old history is off (emc2.history.thinning.enabled=false)');
      } finally {
        await offRun.stop();
      }
      expect(fingerprint(), 'the day made old: every event kept').toEqual(oldDayBefore);
      expect(sql(`select count(*) from ${schema}.history_thinning`), 'no day thinned').toEqual([['0']]);
    }

    // 5. The way back. With PostgreSQL after schema step 2 the old release refuses the newer tables (upgrade.md point 6:
    // restore the pg_dump backup first, which the admin does with PostgreSQL's own tools; the test has none).
    if (store === 'postgresql') {
      const refusedBack = await startRelease(oldFolder, port, 'old-again', [], { https: true, portArg: false }).then(
        async (run) => { await run.stop(); return 'started'; },
        (e: Error) => e.message,
      );
      const consoleFile = /see (.+-console\.log)$/.exec(refusedBack)?.[1];
      const consoleText = consoleFile !== undefined && existsSync(consoleFile) ? readFileSync(consoleFile, 'utf8') : refusedBack;
      note('the way back', `PostgreSQL after schema step 2: ${consoleText.match(/the picture's tables are of schema version \d+[^\r\n]*/)?.[0] ?? refusedBack}`);
      expect(consoleText, 'PostgreSQL: the old release refuses the newer schema and says why').toMatch(/the picture's tables are of schema version 2, newer than this server's 1; use a newer server/);
      ok = true;
      return;
    }
    const back = await startRelease(oldFolder, port, 'old-again', [], { https: true, portArg: false });
    let againBack;
    try {
      const { context, cookie } = await logIn(browser, url);
      againBack = await readBack(url, cookie, filled.plugins);
      await context.close();
    } finally {
      await back.stop();
    }
    expectPictureKept(filled.picture, againBack.picture, 'the old release again');
    expect(Object.keys(filled.settings).filter((id) => !containedIn(filled!.settings[id], againBack.settings[id])), 'the old release again: its settings').toEqual([]);
    expect(againBack.doc, 'the old release again: the admin\'s document').toEqual({ from: 'ita-admin on the old release', n: 2 });
    const later = againBack.picture.objects.filter((o) => (o as { properties?: { name?: string } }).properties?.name === 'T6 after the upgrade').length;
    note('the way back', `the symbol added after the upgrade: ${later === 0 ? 'not there' : 'there'} (${store})`);
    expect(later, 'the file store: the old folder has its own picture').toBe(0);
    ok = true;
  } finally {
    if (schema !== undefined) dropSchema(schema);
    if (ok) rmSync(base, { recursive: true, force: true });
    else {
      removeSecrets(oldFolder);
      removeSecrets(newFolder);
      note('kept folders (secrets removed)', base);
    }
  }
}

test('the upgrade with the file store: --check writes nothing, the upgrade copies data, credentials (same access lists) and settings, the old folder unchanged; the new release starts over HTTPS with login with the old picture, documents, look and every plugin\'s settings (none fallen back); the old folder starts again as the way back (M12 T6, ADR-0076)', async ({ browser }) => {
  await upgradeTest(browser, 'files');
});

test('the upgrade with the picture in PostgreSQL (E1): the same, the backup asked for, the new release reading the old schema, and the old release refusing it after schema step 2 on the way back (M12 T6, ADR-0076, ADR-0068)', async ({ browser }) => {
  test.skip(postgresCredentialsFile === '' || !existsSync(postgresCredentialsFile), 'the ESA\'s PostgreSQL credentials (EMC2_EXTERNAL_ROOT)');
  const c = postgresCredentials();
  test.skip(!(await reachable(c.host, c.port)), `PostgreSQL E1 at ${c.host}:${c.port} does not answer`);
  await upgradeTest(browser, 'postgresql');
});
