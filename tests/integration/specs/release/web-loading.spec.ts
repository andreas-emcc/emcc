// Quick run: @release
// Quick run of this file alone, with two release zips of this platform, the one to test and an older one:
//   $env:EMC2_RELEASE_ZIP = '<this checkout>\releases\<the zip>'
//   $env:EMC2_RELEASE_ZIP_BEFORE = '<this checkout>\releases\<an older zip, e.g. the milestone's RC1>'
//   node tests/integration/run.mjs --skip-build -- specs/release/web-loading.spec.ts
import { createHash } from 'node:crypto';
import { cpSync, existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync, utimesSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { expect, test, type Page, type Response } from '@playwright/test';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { freePort, startRelease, unpack, type Run } from '../../lib/release';

// M10 RC3, the web client's loading after an upgrade (the CDA's content tags, owner AKH A, 2026-11-29: on M10-RC1 an
// upgraded uav-simulation web part showed only after a force reload). Against two built release zips
// (EMC2_RELEASE_ZIP, the one tested, and EMC2_RELEASE_ZIP_BEFORE, an older one; skipped without either):
//  1. the older release, unpacked and started with -standalone on a port, is opened in a browser, and a simulator
//     platform with a uav-simulation camera (its 3D models off) is made; then it is stopped;
//  2. the tested release is unpacked into a folder of its own and takes over the older one's data folder, and its web
//     client's and plugins' files are dated a year back (a copy that keeps older dates: the case AKH A's validation by
//     date got wrong). It is started on the same port; the same browser tab, with its cache, reloads normally (no
//     Ctrl+F5);
//  3. the page is the tested release's: the shell's module script is the tested index.html's, the shell names the
//     tested version in the Help menu, no answer was a 304 for a file whose content changed, and uav-simulation's camera
//     form shows the "Model softness" select once "Show the simulated tracks as 3D models" is ticked (Light, for a camera
//     made before it existed);
//  4. the headers: GET /, /plugins/** and /manual/** carry a weak ETag and no Last-Modified, a matching If-None-Match
//     gets 304 and a date-only If-Modified-Since gets the file; /assets/** keeps its year-long immutable cache.
// The older release's own headers are recorded, not checked.

test.describe.configure({ timeout: 300_000 });

const ZIP = process.env.EMC2_RELEASE_ZIP ?? '';
const BEFORE = process.env.EMC2_RELEASE_ZIP_BEFORE ?? '';
const STARTING = 60_000;
/** A year before any M10 build: the tested release's web files, dated as an older copy. */
const OLD_DATE = new Date('2025-11-30T12:00:00Z');

type Seen = { url: string; status: number; sha: string | null };

function sha(body: Buffer): string {
  return createHash('sha256').update(body).digest('hex');
}

function versionOf(folder: string): string {
  return /emcc\.version=(.*)/.exec(readFileSync(join(folder, 'version.properties'), 'utf8'))![1].trim();
}

/** The hash of the file a release serves at a web path, from its folder; null when it has none. */
function shippedSha(release: string, path: string): string | null {
  const name = decodeURIComponent(path.replace(/[?#].*$/, ''));
  const file = name.startsWith('/plugins/') ? join(release, name) : join(release, 'web', name === '/' ? 'index.html' : name);
  return existsSync(file) ? sha(readFileSync(file)) : null;
}

/** Every file below `folder`, dated `when`. */
function dateBack(folder: string, when: Date): number {
  let n = 0;
  for (const entry of readdirSync(folder, { withFileTypes: true, recursive: true })) {
    if (!entry.isFile()) continue;
    utimesSync(join(entry.parentPath, entry.name), when, when);
    n++;
  }
  return n;
}

/** Records every answer of the server for the page (status, and the body's hash where there is one). */
function recordAnswers(page: Page, base: string): { seen: Seen[]; done: () => Promise<void> } {
  const seen: Seen[] = [];
  const pending: Promise<void>[] = [];
  const on = (response: Response) => {
    if (!response.url().startsWith(base)) return;
    const path = response.url().slice(base.length);
    if (path.startsWith('/api/')) return;
    pending.push((async () => {
      let hash: string | null = null;
      try {
        hash = response.status() === 200 ? sha(await response.body()) : null;
      } catch {
        // a body the page dropped (e.g. on the reload)
      }
      seen.push({ url: path, status: response.status(), sha: hash });
    })());
  };
  page.on('response', on);
  return { seen, done: async () => { page.off('response', on); await Promise.all(pending); } };
}

/** Waits for the shell: the Views tabs, with Simulation. */
async function shellUp(page: Page): Promise<void> {
  await expect(page.getByRole('tablist', { name: 'Views' }).getByRole('tab', { name: 'Simulation', exact: true })).toBeVisible({ timeout: STARTING });
}

async function headers(base: string, path: string, extra: Record<string, string> = {}): Promise<{ status: number; etag: string | null; lastModified: string | null; cacheControl: string | null }> {
  const r = await fetch(`${base}${path}`, { headers: extra, redirect: 'manual' });
  await r.arrayBuffer();
  return { status: r.status, etag: r.headers.get('etag'), lastModified: r.headers.get('last-modified'), cacheControl: r.headers.get('cache-control') };
}

test('after an upgrade on the same address, a normal reload loads the new release\'s shell and plugins (no 304 on a changed file; uav-simulation\'s Model softness shows), and the web files carry a content ETag without Last-Modified while assets/ keeps its immutable cache (M10 RC3, owner AKH A)', async ({ page }) => {
  test.skip(ZIP === '' || BEFORE === '', 'set EMC2_RELEASE_ZIP and EMC2_RELEASE_ZIP_BEFORE to two release zips of this platform, the tested one and an older one');
  for (const zip of [ZIP, BEFORE]) expect(existsSync(zip), `${zip} exists`).toBe(true);
  test.info().annotations.push({ type: 'release zips', description: `${basename(BEFORE)} -> ${basename(ZIP)}` });
  // Short folders of the system's temporary folder (the start script and MAX_PATH), removed at the end.
  const base = mkdtempSync(join(tmpdir(), 'ita-web-'));
  const runs: Run[] = [];
  try {
    const older = unpack(BEFORE, mkdtempSync(join(base, 'a')));
    const newer = unpack(ZIP, mkdtempSync(join(base, 'b')));
    const [olderVersion, newerVersion] = [versionOf(older), versionOf(newer)];
    expect(olderVersion, 'two different releases').not.toBe(newerVersion);
    const port = await freePort();
    const url = `http://127.0.0.1:${port}`;

    // 1. The older release, opened; a platform and a camera made.
    const first = await startRelease(older, port, 'older', ['-standalone']);
    runs.push(first);
    await page.goto(`${url}/`);
    await shellUp(page);
    const olderHeaders = { root: await headers(url, '/'), plugin: await headers(url, '/plugins/uav-simulation/web/index.js') };
    test.info().annotations.push({ type: `${olderVersion}'s headers (recorded only)`, description: JSON.stringify(olderHeaders) });
    const live = await LiveClient.open(url);
    await live.subscribe({ workspaces: ['*'] });
    const layer = createLayer('ITA upgrade', { workspace: 'simulator.simulation' });
    expect(await live.change(layer), 'the Simulation layer').toMatchObject({ outcome: 'applied' });
    const platform = createSymbol(layer.entityId, 0, { name: 'Hawk 1' }) as any;
    platform.data.geometry.coordinates = [17.3, 62.4];
    platform.data.symbol = { standard: 'APP-6D', sidc: '10030100001101000000' };
    expect(await live.change(platform), 'the platform').toMatchObject({ outcome: 'applied' });
    await live.close();
    const made = await fetch(`${url}/api/plugins/uav-simulation/cameras`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ platform: platform.entityId, mode: 'fixed', azimuth: 90, depression: 30, horizontalFov: 20 }),
    });
    expect(made.status, `the camera on ${olderVersion}: ${await made.clone().text()}`).toBe(200);
    await first.stop();
    runs.pop();

    // 2. The tested release takes over: the older one's data, its own web files dated back, the same port.
    rmSync(join(newer, 'data'), { recursive: true, force: true });
    cpSync(join(older, 'data'), join(newer, 'data'), { recursive: true });
    const dated = dateBack(join(newer, 'web'), OLD_DATE) + dateBack(join(newer, 'plugins'), OLD_DATE);
    test.info().annotations.push({ type: 'dated back', description: `${dated} files of web/ and plugins/ to ${OLD_DATE.toISOString()}` });
    expect(statSync(join(newer, 'web', 'index.html')).mtime.getTime(), 'index.html dated back').toBe(OLD_DATE.getTime());
    const second = await startRelease(newer, port, 'newer', ['-standalone']);
    runs.push(second);

    // A normal reload in the same tab.
    const answers = recordAnswers(page, url);
    await page.reload();
    await shellUp(page);
    await answers.done();

    // 3. The page is the tested release's.
    const shippedIndex = readFileSync(join(newer, 'web', 'index.html'), 'utf8');
    const shellScript = /<script type="module"[^>]*src="([^"]+)"/.exec(shippedIndex)![1];
    expect(await page.locator('script[type="module"]').first().getAttribute('src'), 'the shell\'s module script is the tested index.html\'s').toBe(shellScript);
    const notModified = answers.seen.filter((s) => s.status === 304);
    const changed: string[] = [];
    for (const s of notModified) {
      const fresh = await fetch(`${url}${s.url}`);
      const now = sha(Buffer.from(await fresh.arrayBuffer()));
      // Against the older release's own file: the page's answers may end before its last plugin's file is recorded.
      if (shippedSha(older, s.url) !== now) changed.push(s.url);
    }
    const statuses = new Map<number, number>();
    for (const s of answers.seen) statuses.set(s.status, (statuses.get(s.status) ?? 0) + 1);
    test.info().annotations.push({ type: 'the reload\'s answers', description: `${JSON.stringify(Object.fromEntries(statuses))}; 304s: ${notModified.map((s) => s.url).join(' ') || 'none'}` });
    expect(changed, 'no 304 for a file whose content changed').toEqual([]);
    for (const path of ['/', '/plugins/uav-simulation/web/index.js']) {
      const got = answers.seen.find((s) => s.url === path);
      if (got?.status === 200) {
        const disk = path === '/' ? readFileSync(join(newer, 'web', 'index.html')) : readFileSync(join(newer, 'plugins', 'uav-simulation', 'web', 'index.js'));
        expect(got.sha, `${path} as the tested release ships it`).toBe(sha(disk));
      }
    }

    // The version in the Help menu.
    await page.getByRole('button', { name: 'Help', exact: true }).click();
    await expect(page.getByRole('dialog', { name: 'Help' }), 'the Help menu names the tested version').toContainText(`emcc ${newerVersion}`);
    await page.keyboard.press('Escape');

    // uav-simulation's web part: the Model softness, for the camera made before it existed.
    await page.getByRole('tablist', { name: 'Views' }).getByRole('tab', { name: 'Simulation', exact: true }).click();
    // Side panels start collapsed (T-153): the Cameras panel's header expands it.
    const toggle = page.locator('section.panel > header .panel-toggle', { hasText: 'Cameras' }).filter({ visible: true }).first();
    await expect(toggle).toBeVisible();
    if ((await toggle.getAttribute('aria-expanded')) === 'false') await toggle.click();
    const cameras = page.getByRole('region', { name: 'Cameras', exact: true }).first();
    await expect(cameras).toBeVisible();
    await cameras.getByRole('list', { name: 'Cameras' }).getByRole('button').first().click();
    const form = cameras.getByRole('form', { name: /^Camera on / });
    const models = form.getByLabel('Show the simulated tracks as 3D models');
    await expect(models).not.toBeChecked();
    await expect(form.getByLabel('Model softness'), 'no Model softness while the models are off').toHaveCount(0);
    await models.check();
    const softness = form.getByLabel('Model softness');
    await expect(softness, 'the Model softness select once the models are on').toBeVisible();
    await expect(softness, 'Light, for a camera made before it existed').toHaveValue('1');
    expect(await softness.locator('option').allTextContents(), 'its four steps').toEqual(['Off', 'Light', 'Medium', 'Strong']);
    await page.screenshot({ path: test.info().outputPath('model-softness.png') });

    // 4. The headers.
    const assetPath = shellScript;
    const checked: Record<string, Awaited<ReturnType<typeof headers>>> = {};
    for (const path of ['/', '/plugins/uav-simulation/web/index.js', '/plugins/fmv/web/index.js', '/manual/', '/manual/index.html']) {
      const h = await headers(url, path);
      checked[path] = h;
      expect(h.status, `GET ${path}`).toBe(200);
      expect(h.etag ?? '', `${path}: a weak ETag`).toMatch(/^W\/"[0-9a-f]{32}"$/);
      expect(h.lastModified, `${path}: no Last-Modified`).toBeNull();
      expect((await headers(url, path, { 'If-None-Match': h.etag! })).status, `${path}: a matching If-None-Match gets 304`).toBe(304);
      expect((await headers(url, path, { 'If-Modified-Since': new Date(Date.now() + 86_400_000).toUTCString() })).status, `${path}: a date-only If-Modified-Since gets the file`).toBe(200);
    }
    const asset = await headers(url, assetPath);
    checked[assetPath] = asset;
    test.info().annotations.push({ type: `${newerVersion}'s headers`, description: JSON.stringify(checked) });
    expect(asset.status, `GET ${assetPath}`).toBe(200);
    expect(asset.cacheControl ?? '', `${assetPath}: the year-long immutable cache`).toMatch(/max-age=31536000/);
    expect(asset.cacheControl ?? '', `${assetPath}: immutable`).toMatch(/immutable/);
  } finally {
    for (const run of runs) await run.stop();
    for (const a of test.info().annotations) console.log(`${a.type}: ${a.description}`);
    rmSync(base, { recursive: true, force: true });
  }
});
