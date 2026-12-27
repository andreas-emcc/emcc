// Quick run: @plugin-fmv @plugin-uav-simulation @login @streams
// Quick run of this file alone (needs an ffmpeg with h264_mf, Keycloak, and an installed Edge or Chrome):
//   $env:EMC2_FMV_FFMPEG = '<an ffmpeg.exe, e.g. tools\ffmpeg\out\ffmpeg.exe of a checkout that built it>'
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'
//   node tests/integration/run.mjs --skip-build --keycloak -- specs/external/m12-wall.spec.ts
import { availableParallelism } from 'node:os';
import { expect, test, type Browser, type BrowserContext, type Locator, type Page } from '@playwright/test';
import { useTestRealm, withLoginServer, type LoginRun } from '../../lib/login';
import { freeUdpPort } from '../../lib/udp-peer.mjs';
import { fmvSettings, flyCamera, installedBrowser, json, makeImagery, type ApiTarget, type State } from '../../lib/uav';

// M12 T3 (ADR-0072; fmv brief section 15, functions 55 to 61, criterion 99; PCA-fmv's F3) in a real browser (an
// installed Edge or Chrome, headless: Playwright's own Chromium plays no H.264), with login (Keycloak):
//   - four uav-simulation cameras, each to an fmv output link looped back into an input link;
//   - the admin opens the wall from the FMV panel: Videos chooses the four, Grid "Auto" is 2 × 2 and 4 × 1 is chosen,
//     all four play; Teams with a changed focus, the four players playing on;
//   - a tile's Pop out opens the video window, which plays, while the tile plays on;
//   - the main window reloaded, then minimised: the wall and the pop-out play on;
//   - the wall closed and opened again: the four, Teams and the focus restored;
//   - a second browser profile (another user, the editor): its wall is its own, empty;
//   - a user without plugin.fmv.view: no Wall button, and the wall's window page says "You may not watch FMV streams.";
//   - the admin logs out: the wall and the pop-out say "Logged out", their videos stopped.
// Criterion 100 (the six connections; with PCA-fmv's cap of 4, owner AWS B, in place of the brief's wall of 5):
//   - wallMaxVideos 5 is refused;
//   - with the full wall of 4 and the pop-out playing, the main window still answers (a request of its own, then the
//     reload above);
//   - a second pop-out takes the last connection: the main window's request waits, and answers once it is closed.
// The answers of 400 or more are watched (watchAnswers): a 401 of a page's list or vehicle-links read as the session
// ends (RACE), one per page and read, is the only one let through. The first wall's 404 is gone (PCA-fmv's fix,
// pca-fmv/m12-wall-list). On a computer of fewer than 5 cores the compute tasks are raised to 4 (COMPUTE_THREADS).
// Skipped, with the reason, without EMC2_FMV_FFMPEG, Keycloak or an installed Edge or Chrome. About 2 to 4 minutes.
// EMC2_HEADED=1: with the windows shown (see HEADED).

test.describe.configure({ timeout: 480_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
/** EMC2_HEADED=1 shows the browser's windows (the main window then really minimised on the screen). Headless by default. */
const HEADED = process.env.EMC2_HEADED === '1';
const realm = useTestRealm();
const CAMERAS = 4;
/**
 * ECore's compute tasks of all plugins: by default the cores minus one (ADR-0064 point 4), so 3 on a 4-core computer,
 * where fmv refuses the fourth camera's render task a thread (the Linux host, T7, 2026-12-21). At least one per camera,
 * as an admin sets it there.
 */
const COMPUTE_THREADS = Math.max(CAMERAS, availableParallelism() - 1);
const title = (i: number) => `ITA wall ${i}`;
/** Four routes east of Sundsvall over the checkerboard imagery (latitude ≠ longitude), one per camera. */
const route = (i: number): [number, number][] => [[17.2 + 0.05 * i, 62.3], [17.25 + 0.05 * i, 62.31]];

const PERMISSIONS = {
  'plugin.fmv.view': ['admins', 'editors'],
  'plugin.simulator.view': ['sim-viewers', 'admins'],
  'plugin.simulator.edit': ['sim-editors', 'admins'],
  'plugin.simulator.run': ['sim-runners', 'admins'],
  'plugin.uav-simulation.view': ['admins'],
  'plugin.uav-simulation.edit': ['admins'],
  'plugin.uav-simulation.run': ['admins'],
};

const note = (what: string) => console.log(`[m12-wall] ${what}`);

/**
 * Every answer of 400 or more, by user. None is let through but RACE below. (Until PCA-fmv's fix, each user's first
 * wall got `404 GET /api/user-documents/fmv/wall`; that read is now checked like any other.)
 */
const failedAnswers: string[] = [];
/**
 * Logging out races each page's own reads (every 2 s): the stream list (the main window's FMV panel, the wall, the
 * pop-out) and the main window's vehicle links (F5). A read sent as the session ends gets `401` once, before its page
 * learns it is logged out (seen in 3 of 5 runs on 2026-12-20; on the Linux host, T7, 2026-12-21: three of the list,
 * one of the vehicle links). Only those, at most one per page and read, and only between the click on Log out and
 * both windows saying "Logged out", are let through; none may follow.
 */
const RACE = /^401 GET .*\/api\/plugins\/fmv\/(streams|vehicle-links)$/;
let loggingOut = false;
const raced: string[] = [];
function watchAnswers(context: BrowserContext, who: string): void {
  context.on('response', (r) => {
    if (r.status() < 400) return;
    const line = `${r.status()} ${r.request().method()} ${new URL(r.url()).origin}${new URL(r.url()).pathname}`;
    let from = '?';
    try {
      const u = new URL(r.frame().url());
      from = `${u.pathname}${u.hash.slice(0, 40)}`;
    } catch {
      // a request with no frame (a worker's)
    }
    if (loggingOut && RACE.test(line)) {
      raced.push(`${line} (from ${from})`);
      return;
    }
    failedAnswers.push(line);
    note(`${who}: ${line} (from ${from})`);
  });
}

/** Each video element's currentTime, now and 2 s later: all advance. */
async function playing(page: Page, what: string, count?: number): Promise<void> {
  const times = () => page.evaluate(() => [...document.querySelectorAll('video')].map((v) => v.currentTime));
  await expect.poll(async () => {
    const before = await times();
    await page.waitForTimeout(2_000);
    const after = await times();
    if (count !== undefined && after.length !== count) return `${after.length} videos`;
    const stuck = after.filter((t, i) => !(t > (before[i] ?? 0) + 0.5));
    return after.length === 0 ? 'no video' : stuck.length === 0 ? 'playing' : `${stuck.length} of ${after.length} not advancing (${JSON.stringify(after)})`;
  }, { timeout: 60_000, intervals: [0], message: `${what}: every video plays` }).toBe('playing');
}

/** Opens the wall from the FMV panel; resolves with its window (a new page, or the one already open). */
async function openWall(context: BrowserContext, main: Page): Promise<Page> {
  const wallButton = main.getByRole('button', { name: 'Wall', exact: true });
  await expect(wallButton).toBeVisible({ timeout: 30_000 });
  const opened = context.waitForEvent('page', { timeout: 10_000 });
  await wallButton.click();
  const wall = await opened;
  await wall.waitForLoadState();
  await expect(wall.getByRole('toolbar', { name: 'Wall' })).toBeVisible({ timeout: 30_000 });
  return wall;
}

function tiles(wall: Page): Locator {
  return wall.locator('section.fmv-wall-tile');
}

/**
 * A request of the page's own (the list the FMV panel reads): its time in ms, or null if it got no answer within `ms`
 * (then aborted, so it frees its place in the browser's queue).
 */
function answers(page: Page, ms: number): Promise<number | null> {
  return page.evaluate(async (ms) => {
    const abort = new AbortController();
    const timer = setTimeout(() => abort.abort(), ms);
    const t0 = performance.now();
    try {
      await (await fetch('/api/plugins/fmv/streams', { signal: abort.signal, cache: 'no-store' })).text();
      return Math.round(performance.now() - t0);
    } catch {
      return null;
    } finally {
      clearTimeout(timer);
    }
  }, ms);
}

async function minimise(page: Page, state: 'minimized' | 'normal'): Promise<string> {
  const cdp = await page.context().newCDPSession(page);
  const { windowId } = await cdp.send('Browser.getWindowForTarget');
  await cdp.send('Browser.setWindowBounds', { windowId, bounds: { windowState: state } });
  const bounds = await cdp.send('Browser.getWindowBounds', { windowId });
  await cdp.detach();
  return bounds.bounds.windowState ?? '?';
}

test('M12 T3: the FMV wall live — Grid Auto and 4 × 1, Teams, a tile\'s pop-out beside it, the six connections (criterion 100), the main window reloaded and minimised, the choices restored, a second profile\'s own wall, no right, logged out', async ({}, testInfo) => {
  test.skip(FFMPEG === undefined, 'EMC2_FMV_FFMPEG names no ffmpeg (an ffmpeg with h264_mf)');
  const browser: Browser | null = await installedBrowser({ headless: !HEADED });
  test.skip(browser === null, 'no installed Edge or Chrome (Playwright\'s Chromium plays no H.264)');
  try {
    await withLoginServer(testInfo, browser!, realm(), async (run: LoginRun) => {
      const { context, page: main } = await run.logIn('admin');
      watchAnswers(context, 'admin');
      const admin: ApiTarget = { baseUrl: run.server.baseUrl, headers: { Cookie: await run.cookieOf(context), Origin: run.server.baseUrl } };

      // Four cameras, each to an output link looped back into an input link
      const imagery = testInfo.outputPath('imagery');
      makeImagery(imagery);
      const ports: number[] = [];
      for (let i = 0; i < CAMERAS; i++) ports.push(await freeUdpPort());
      const values = await fmvSettings(admin, (v) => ({
        ...v, imageryFolder: imagery, wallMaxVideos: 4,
        links: ports.flatMap((port, i) => [
          { name: `ita-wall-out-${i + 1}`, direction: 'out', mode: 'udp', address: '127.0.0.1', port },
          { name: `ita-wall-in-${i + 1}`, direction: 'in', mode: 'udp', port },
        ]),
      }));
      // Criterion 100: the cap of 4 (owner AWS B), checked by the server
      const five = await fetch(`${admin.baseUrl}/api/settings/plugins/fmv`, {
        method: 'PUT', headers: { ...admin.headers, 'Content-Type': 'application/json' }, body: JSON.stringify({ ...values, wallMaxVideos: 5 }),
      });
      note(`wallMaxVideos 5: ${five.status} ${await five.text()}`);
      expect(five.status, 'wallMaxVideos 5 refused').toBe(400);
      expect((await json(admin, 'GET', '/api/settings/plugins/fmv')).values.wallMaxVideos, 'the setting kept').toBe(4);
      const live = await run.live(context);
      await live.subscribe({ workspaces: ['*'] });
      try {
        for (let i = 0; i < CAMERAS; i++) {
          const out = (values.links as State[]).find((l) => l.name === `ita-wall-out-${i + 1}`)!;
          await flyCamera(admin, live, out.id, { route: route(i), speed: 20, altitude: 400, azimuth: 90, depression: 30, fov: 20, mission: title(i + 1) });
        }
      } finally {
        await live.close();
      }
      await expect.poll(async () => ((await json(admin, 'GET', '/api/plugins/fmv/streams')) as State[])
        .filter((s) => s.state === 'live').length, { timeout: 90_000, message: 'four input streams live' }).toBe(CAMERAS);
      const streams = (await json(admin, 'GET', '/api/plugins/fmv/streams')) as State[];
      note(`streams: ${streams.map((s) => `${s.title}/${s.name}/${s.state}`).join(', ')}`);
      const inNames = streams.filter((s) => String(s.name).startsWith('ita-wall-in')).map((s) => String(s.name));
      expect(inNames, 'the four input links in the list').toHaveLength(CAMERAS);

      // The wall: Videos, Grid Auto 2 × 2, then 4 × 1
      let wall = await openWall(context, main);
      await expect(wall.getByText('No videos on the wall. Choose them under Videos.')).toBeVisible();
      await wall.getByRole('button', { name: /^Videos \(0 of 4\)$/ }).click();
      const popover = wall.getByRole('dialog', { name: 'Videos on the wall' });
      for (const name of inNames) await popover.locator('.fmv-wall-choice').filter({ hasText: name }).getByRole('checkbox').check();
      await expect(wall.getByRole('button', { name: /^Videos \(4 of 4\)$/ })).toBeVisible();
      await wall.keyboard.press('Escape');
      await expect(tiles(wall)).toHaveCount(4);
      await expect(wall.locator('.fmv-wall-tiles')).toHaveAttribute('data-layout', '2x2');
      await playing(wall, 'Grid Auto', 4);
      const layout = wall.getByRole('combobox', { name: 'Layout' });
      note(`layouts for 4: ${(await layout.locator('option').allTextContents()).join(' | ')}`);
      await layout.selectOption({ label: '4 × 1' });
      await expect(wall.locator('.fmv-wall-tiles')).toHaveClass(/fmv-wall-cols-4 .*fmv-wall-rows-1|fmv-wall-rows-1.*fmv-wall-cols-4/);
      const boxes = await tiles(wall).evaluateAll((ts) => ts.map((t) => t.getBoundingClientRect().top));
      expect(new Set(boxes.map(Math.round)).size, '4 × 1: the four tiles in one row').toBe(1);
      await playing(wall, '4 × 1', 4);

      // Teams, then another focus
      await wall.getByRole('button', { name: 'Teams', exact: true }).click();
      await expect(wall.locator('section.fmv-wall-focus')).toHaveCount(1);
      await expect(wall.locator('section.fmv-wall-mini')).toHaveCount(3);
      const focusBefore = await wall.locator('section.fmv-wall-focus').getAttribute('data-link');
      const pick = wall.locator('section.fmv-wall-mini').nth(1);
      const picked = (await pick.getAttribute('data-link'))!;
      await pick.locator('button.fmv-wall-pick').click();
      await expect(wall.locator('section.fmv-wall-focus')).toHaveAttribute('data-link', picked);
      note(`Teams: focus ${focusBefore} → ${picked}`);
      await playing(wall, 'Teams with the new focus', 4);

      // A tile's Pop out: the video window plays, the tile plays on
      const popped = wall.locator('section.fmv-wall-mini').first();
      const poppedTitle = (await popped.getAttribute('aria-label'))!;
      const opened = context.waitForEvent('page', { timeout: 10_000 });
      await popped.getByRole('button', { name: 'Pop out', exact: true }).click();
      const video = await opened;
      await video.waitForLoadState();
      await expect(video).toHaveTitle(`${poppedTitle} – emcc`, { timeout: 20_000 });
      await playing(video, 'the video window', 1);
      await playing(wall, 'the wall beside the pop-out', 4);

      // Criterion 100: a full wall and a pop-out leave the main window a connection; a second pop-out takes it
      const free = await answers(main, 5_000);
      note(`the main window with a wall of 4 and a pop-out: answered in ${free} ms`);
      expect(free, 'the main window answers beside a wall of 4 and a pop-out').not.toBeNull();
      const secondTile = wall.locator('section.fmv-wall-mini').nth(1);
      const openedSecond = context.waitForEvent('page', { timeout: 10_000 });
      await secondTile.getByRole('button', { name: 'Pop out', exact: true }).click();
      const video2 = await openedSecond;
      await video2.waitForLoadState();
      await playing(video2, 'the second pop-out', 1);
      const waiting = await answers(main, 5_000);
      note(`the main window with a second pop-out: ${waiting === null ? 'no answer in 5 s' : `answered in ${waiting} ms`}`);
      expect(waiting, 'the second pop-out took the last connection: the main window waits').toBeNull();
      await video2.close();
      const again = await answers(main, 10_000);
      note(`the second pop-out closed: answered in ${again} ms`);
      expect(again, 'the main window answers once the second pop-out is closed').not.toBeNull();
      await playing(wall, 'the wall after the second pop-out', 4);
      await playing(video, 'the first pop-out after the second', 1);

      // The main window reloaded, then minimised
      await main.reload();
      await expect(main.getByRole('button', { name: 'Wall', exact: true })).toBeVisible({ timeout: 30_000 });
      await playing(wall, 'the wall after the main window\'s reload', 4);
      await playing(video, 'the pop-out after the main window\'s reload', 1);
      const state = await minimise(main, 'minimized');
      const visibility = await main.evaluate(() => document.visibilityState);
      // Under Playwright the page reports "visible" even in a minimised window, headed too (seen 2026-12-20): the check is
      // the window's own state and the other windows playing on
      note(`the main window ${state}, its page ${visibility}${HEADED ? ' (headed)' : ' (headless)'}`);
      expect(state, 'the main window minimised').toBe('minimized');
      await playing(wall, 'the wall with the main window minimised', 4);
      await playing(video, 'the pop-out with the main window minimised', 1);
      await minimise(main, 'normal');

      // Closed and opened again: the choices restored from the user document
      await wall.waitForTimeout(1_500); // written about 1 s after the last change (it is also written on close)
      await wall.close();
      wall = await openWall(context, main);
      await expect(tiles(wall)).toHaveCount(4);
      await expect(wall.getByRole('button', { name: 'Teams', exact: true })).toHaveAttribute('aria-pressed', 'true');
      await expect(wall.locator('section.fmv-wall-focus')).toHaveAttribute('data-link', picked);
      await playing(wall, 'the wall opened again', 4);

      // A second profile: another user's wall is its own
      const second = await run.logIn('editor');
      watchAnswers(second.context, 'editor');
      const otherWall = await openWall(second.context, second.page);
      await expect(otherWall.getByText('No videos on the wall. Choose them under Videos.')).toBeVisible();
      await expect(tiles(wall), 'the admin\'s wall unchanged').toHaveCount(4);
      await otherWall.close();

      // Without plugin.fmv.view: no Wall button, and the wall's page refuses
      const viewer = await run.logIn('viewer');
      watchAnswers(viewer.context, 'viewer');
      await expect(viewer.page.getByRole('button', { name: 'Wall', exact: true })).toHaveCount(0);
      const refused = await viewer.context.newPage();
      await refused.goto(new URL(wall.url()).pathname + new URL(wall.url()).hash);
      await expect(refused.getByText('You may not watch FMV streams.')).toBeVisible({ timeout: 30_000 });
      expect(await refused.locator('video').count(), 'no player without the right').toBe(0);

      // Logging out stops the wall and the pop-out
      loggingOut = true;
      await main.getByRole('button', { name: 'Log out' }).click();
      for (const [page, what] of [[wall, 'the wall'], [video, 'the pop-out']] as const) {
        await expect(page.getByRole('heading', { name: 'Logged out' }), `${what}: Logged out`).toBeVisible({ timeout: 30_000 });
        expect(await page.locator('video').count(), `${what}: no player left`).toBe(0);
      }
      loggingOut = false;
      note(`the reads as the session ended: ${raced.length ? raced.join(', ') : 'none'}`);
      const perPage = new Map<string, number>();
      for (const r of raced) perPage.set(r, (perPage.get(r) ?? 0) + 1);
      expect([...perPage].filter(([, n]) => n > 1), 'at most one raced read per page and read').toEqual([]);
      const at = failedAnswers.length;
      await wall.waitForTimeout(6_000); // the wall reads its list every 2 s while it plays: no more reads once logged out
      expect(failedAnswers.length - at, 'no answer of 400 or more in the 6 s after "Logged out"').toBe(0);
      expect(failedAnswers, 'no answer of 400 or more (but the raced reads)').toEqual([]);
    }, { allowConsoleErrors: /^Failed to load resource: the server responded with a status of 401/, permissions: PERMISSIONS, serverArgs: [`--emc2.conversions.ffmpeg=${FFMPEG}`, '--emc2.conversions.max=6', `--emc2.compute.max-threads=${COMPUTE_THREADS}`] });
  } finally {
    await browser?.close();
  }
});
