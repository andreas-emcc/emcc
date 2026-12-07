// Quick run: @login @settings
// Quick run of this file alone: node tests/integration/run.mjs --skip-build --keycloak -- specs/keycloak/settings-transfer.spec.ts
import { expect, test } from '@playwright/test';
import { useTestRealm, withLoginServer } from '../../lib/login';

// settings.admin for the settings export and import (ADR-0065; M10 C2; server/README.md, "Settings export and import")
// against a real Keycloak: without a login both answer 401; the editor and the viewer, without settings.admin, 403, and
// their import changes nothing; the setter (settings.admin only) exports and imports. The rest of C2 without login:
// flows/m10-settings-transfer.spec.ts. Runs only with run.mjs --keycloak.

test.describe.configure({ timeout: 180_000 });

const realm = useTestRealm();

test('settings.admin: the export and the import answer 401 without a login and 403 to the editor and the viewer, whose import changes nothing; the setter exports, and imports with the server\'s report', async ({ browser }, testInfo) => {
  await withLoginServer(testInfo, browser, realm(), async (run) => {
    const setter = await run.logIn('setter');
    const exported = await run.api(setter.context, '/api/settings/export');
    expect(exported.status, 'setter: export').toBe(200);
    const file = await exported.json();
    expect(file.format).toBe('emcc-settings/1');
    const look = async () => (await (await run.api(setter.context, '/api/config')).json()).defaultLook;
    const before = await look();
    const changed = JSON.stringify({ ...file, general: { defaultLook: before === 'signal' ? 'chart-room' : 'signal' } });
    const post = (cookie: Record<string, string>) => ({ method: 'POST', headers: { 'Content-Type': 'application/json', ...cookie }, body: changed });

    // No login.
    expect((await fetch(`${run.server.baseUrl}/api/settings/export`, { redirect: 'manual' })).status, 'no login: export').toBe(401);
    expect((await fetch(`${run.server.baseUrl}/api/settings/import`, { ...post({}), redirect: 'manual' })).status, 'no login: import').toBe(401);

    // Without settings.admin.
    for (const user of ['editor', 'viewer'] as const) {
      const { context } = await run.logIn(user);
      expect((await run.api(context, '/api/settings/export')).status, `${user}: export`).toBe(403);
      expect((await run.api(context, '/api/settings/import', post({}))).status, `${user}: import`).toBe(403);
    }
    expect(await look(), 'nothing imported').toBe(before);

    // The setter.
    const imported = await run.api(setter.context, '/api/settings/import', post({}));
    const report = await imported.json();
    testInfo.annotations.push({ type: 'setter: report', description: JSON.stringify(report) });
    expect(imported.status, 'setter: import').toBe(200);
    expect(report).toMatchObject({ skipped: [], warnings: [] });
    expect(report.applied).toBeGreaterThanOrEqual(1);
    expect(await look(), 'the setter\'s import applied').not.toBe(before);
  });
});
