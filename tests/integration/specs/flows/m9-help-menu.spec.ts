// Quick run: @always
import { mkdirSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '../../fixtures';
import { pageQuiet } from '../../lib/barrier';
import { expectStatus, openStatus, withM0 } from '../../lib/m0';

// The help menu of M9 RC2 (owner ACQ, 2026-11-18) in a developer run, on the run's shared server (no release, so no
// version.properties, no manual/ and no THIRD-PARTY-NOTICES.txt): GET /api/health's "version" is {name: "dev", sdk},
// "manual" and "licences" false, GET /manual/ and /licences are 404; the shell's "?" button (named "Help",
// web/shell/src/ui/HelpMenu.tsx) opens the Help popover with the line "emcc · dev build · SDK <sdk>" (help.ts).
// M10 C3 (the CDA's; MCA, 2026-11-24): the menu's items are Status, then Manual and Licences, the last two greyed out
// as "… not installed" here; Status opens the shell's status (the Status panel is gone) in a pop-over at the button,
// closed with Close or Escape, the focus back on Help. GET/HEAD /licences serves the release folder's
// THIRD-PARTY-NOTICES.txt without login, 404 without it, and GET /api/health's "licences" says which (the last test
// gives a server of its own a release folder with the file). M10 (owner AMH A; cda/admin-manual-menu): "Administrators
// manual" after Manual, greyed out as "Administrators manual not installed" without manual/admin/; GET /api/health's
// "adminManual" says which; with only manual/admin/index.html in the release folder it opens /manual/admin/ in a new
// tab, served without login, while Manual stays greyed out (each on its own). The release's side is
// release/help-menu.spec.ts's.

test('a developer run: GET /api/health\'s version is "dev" with the SDK, manual, adminManual and licences false, /licences 404; the "?" menu shows "emcc · dev build · SDK …", Status, and "Manual not installed", "Administrators manual not installed" and "Licences not installed", disabled (M9 RC2, owner ACQ; M10 C3; M10 owner AMH A)', async ({ page, request }) => {
  const health = await (await request.get('/api/health')).json();
  test.info().annotations.push({ type: 'GET /api/health', description: JSON.stringify(health) });
  expect(health.version, 'no version.properties: "dev" and the SDK').toEqual({ name: 'dev', sdk: expect.stringMatching(/^\d+\.\d+\.\d+$/) });
  expect(health.manual, 'no manual/ folder').toBe(false);
  expect((await request.get('/manual/', { maxRedirects: 0 })).status(), 'GET /manual/ without the folder').toBe(404);
  expect(health.adminManual, 'no manual/admin/ folder').toBe(false);
  expect((await request.get('/manual/admin/', { maxRedirects: 0 })).status(), 'GET /manual/admin/ without the folder').toBe(404);
  expect(health.licences, 'no THIRD-PARTY-NOTICES.txt').toBe(false);
  expect((await request.get('/licences', { maxRedirects: 0 })).status(), 'GET /licences without the notices').toBe(404);
  expect((await request.head('/licences', { maxRedirects: 0 })).status(), 'HEAD /licences without the notices').toBe(404);

  await page.goto('/');
  await page.getByRole('button', { name: 'Help', exact: true }).click();
  const popover = page.getByRole('dialog', { name: 'Help' });
  const menu = popover.getByRole('menu', { name: 'Help' });
  await expect(menu).toBeVisible();
  await expect(popover.locator('.help-version'), 'the version line').toHaveText(`emcc · dev build · SDK ${health.version.sdk}`);
  test.info().annotations.push({ type: 'the "?" menu', description: (await popover.innerText()).replace(/\s+/g, ' ').trim() });
  await expect(menu.getByRole('menuitem'), 'Status first, then Manual, Administrators manual and Licences').toHaveText(['Status', 'Manual not installed', 'Administrators manual not installed', 'Licences not installed']);
  await expect(menu.getByRole('menuitem', { name: 'Status', exact: true }), 'Status, also without a release').toBeEnabled();
  const manual = menu.getByRole('menuitem', { name: 'Manual not installed', exact: true });
  await expect(manual, '"Manual" greyed out').toBeDisabled();
  const adminManual = menu.getByRole('menuitem', { name: 'Administrators manual not installed', exact: true });
  await expect(adminManual, '"Administrators manual" greyed out').toBeDisabled();
  const licences = menu.getByRole('menuitem', { name: 'Licences not installed', exact: true });
  await expect(licences, '"Licences" greyed out').toBeDisabled();

  // Disabled: a click opens no tab.
  let opened = false;
  page.context().once('page', () => (opened = true));
  await manual.click({ force: true });
  await adminManual.click({ force: true });
  await licences.click({ force: true });
  await pageQuiet(page, 500, { marker: false }); // the wait, then the page's own tasks (TEST-5)
  expect(opened, 'no new tab').toBe(false);

  // Escape closes it.
  await page.keyboard.press('Escape');
  await expect(popover).toBeHidden();
});

test('the help menu\'s Status (M10 C3): the server, the live picture and the plugins in a pop-over at the "?" button, closed with Close and with Escape, the focus back on Help; no Status panel', async ({ page }) => {
  await page.goto('/');
  await expectStatus(page, 'Live picture', 'Live picture: connected', 30_000);
  await expect(page.getByRole('region', { name: 'Status', exact: true }), 'no Status panel').toHaveCount(0);
  const help = page.getByRole('button', { name: 'Help', exact: true });

  const status = await openStatus(page);
  await expect(status.getByRole('status', { name: 'Server', exact: true })).toHaveText('Server: UP (ECore RUNNING)');
  await expect(status.getByRole('status', { name: 'Live picture', exact: true })).toHaveText('Live picture: connected');
  await expect(status.getByText(/^Plugins \(\d+\)$/), 'the plugin list').toBeVisible();
  test.info().annotations.push({ type: 'the Status pop-over', description: (await status.innerText()).replace(/\s+/g, ' ').trim() });
  await status.getByRole('button', { name: 'Close', exact: true }).click();
  await expect(status, 'closed with Close').toBeHidden();
  await expect(help, 'the focus back on Help').toBeFocused();

  await openStatus(page);
  await page.keyboard.press('Escape');
  await expect(status, 'closed with Escape').toBeHidden();
  await expect(help, 'the focus back on Help').toBeFocused();
});

test('with the release folder\'s THIRD-PARTY-NOTICES.txt (M10 C3): GET and HEAD /licences serve it as UTF-8 text, GET /api/health\'s "licences" is true, and the menu\'s Licences opens it in a new tab', async ({ browser }, testInfo) => {
  const release = testInfo.outputPath('release');
  mkdirSync(release, { recursive: true });
  const notices = 'emcc third-party notices (an ITA test file)\n\nÅ Ä Ö – © 2026\n';
  writeFileSync(join(release, 'THIRD-PARTY-NOTICES.txt'), notices, 'utf8');
  await withM0(testInfo, browser, async ({ server, open }) => {
    const health = await (await fetch(`${server.baseUrl}/api/health`)).json();
    testInfo.annotations.push({ type: 'GET /api/health', description: JSON.stringify(health) });
    expect(health.licences, 'the notices are there').toBe(true);
    const got = await fetch(`${server.baseUrl}/licences`, { redirect: 'manual' });
    expect(got.status, 'GET /licences').toBe(200);
    expect(got.headers.get('content-type') ?? '', 'as UTF-8 text').toMatch(/^text\/plain;\s*charset=UTF-8$/i);
    expect(await got.text(), 'the file as it is').toBe(notices);
    expect((await fetch(`${server.baseUrl}/licences`, { method: 'HEAD', redirect: 'manual' })).status, 'HEAD /licences').toBe(200);

    const page = await open();
    await page.getByRole('button', { name: 'Help', exact: true }).click();
    const licences = page.getByRole('menu', { name: 'Help' }).getByRole('menuitem', { name: 'Licences', exact: true });
    await expect(licences).toBeEnabled();
    const [tab] = await Promise.all([page.context().waitForEvent('page'), licences.click()]);
    await tab.waitForLoadState();
    expect(new URL(tab.url()).pathname, 'the new tab opens /licences').toBe('/licences');
    await expect(tab.locator('body'), 'the notices').toContainText('Å Ä Ö – © 2026');
  }, { serverArgs: [`--emc2.release.directory=${release}`] });
});

test('with only the release folder\'s manual/admin/index.html (M10, owner AMH A): GET /api/health\'s "adminManual" is true and "manual" false, GET /manual/admin/ serves it without login and /manual/admin redirects there, and the menu\'s "Administrators manual" opens it in a new tab while "Manual not installed" stays greyed out', async ({ browser }, testInfo) => {
  const release = testInfo.outputPath('release');
  mkdirSync(join(release, 'manual', 'admin'), { recursive: true });
  const index = '<!doctype html><html><head><meta charset="utf-8"><title>ITA admin manual</title></head><body><h1>ITA admin manual</h1></body></html>\n';
  writeFileSync(join(release, 'manual', 'admin', 'index.html'), index, 'utf8');
  await withM0(testInfo, browser, async ({ server, open }) => {
    const health = await (await fetch(`${server.baseUrl}/api/health`)).json();
    testInfo.annotations.push({ type: 'GET /api/health', description: JSON.stringify(health) });
    expect(health.adminManual, 'the Administrators Manual is there').toBe(true);
    expect(health.manual, 'the User Manual is not').toBe(false);
    const got = await fetch(`${server.baseUrl}/manual/admin/`, { redirect: 'manual' });
    expect(got.status, 'GET /manual/admin/').toBe(200);
    expect(await got.text(), 'its index as it is').toBe(index);
    const slashless = await fetch(`${server.baseUrl}/manual/admin`, { redirect: 'manual' });
    expect(slashless.status, '/manual/admin redirects').toBeGreaterThanOrEqual(301);
    expect(new URL(slashless.headers.get('location') ?? '', server.baseUrl).pathname, 'to /manual/admin/').toBe('/manual/admin/');

    const page = await open();
    await page.getByRole('button', { name: 'Help', exact: true }).click();
    const menu = page.getByRole('menu', { name: 'Help' });
    await expect(menu.getByRole('menuitem'), 'each on its own').toHaveText(['Status', 'Manual not installed', 'Administrators manual', 'Licences not installed']);
    const admin = menu.getByRole('menuitem', { name: 'Administrators manual', exact: true });
    await expect(admin).toBeEnabled();
    const [tab] = await Promise.all([page.context().waitForEvent('page'), admin.click()]);
    await tab.waitForLoadState();
    expect(new URL(tab.url()).pathname, 'the new tab opens /manual/admin/').toMatch(/^\/manual\/admin\/(index\.html)?$/);
    await expect(tab, 'the file the release has').toHaveTitle('ITA admin manual');
  }, { serverArgs: [`--emc2.release.directory=${release}`] });
});
