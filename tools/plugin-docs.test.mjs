// Tests for tools/plugin-docs.mjs: the page set, links, anchors and a whole build of the real docs/plugins/.
import assert from 'node:assert/strict';
import test from 'node:test';
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { buildPluginDocs, htmlName, pageList, renderer, resolveLink, slugger } from './plugin-docs.mjs';
import { kitReadme, sdkVersions } from './sdk-kit.mjs';

test('the page set holds the guides, the cookbook and the reference, and none of the internal notes (ALO A)', () => {
  const pages = pageList().map((p) => p.page);
  for (const p of ['design-pattern.md', 'sdk-v1.md', 'in-out/playbook.md', 'cookbook/README.md', 'cookbook/input-link.md', 'reference/README.md', 'reference/manifest.md']) {
    assert.ok(pages.includes(p), p);
  }
  for (const p of pages) assert.ok(!/^(briefs\/|for-agents|sdk-v0|sdk-1\.x-requests|w1-guards)/.test(p), p);
  assert.equal(new Set(pages).size, pages.length, 'each page once');
  assert.equal(pages.indexOf('cookbook/README.md'), 0, 'the start pages first');
});

test('links: a page of the set goes to its HTML, an asset and the web stay, the rest of the repository becomes a path', () => {
  const set = new Set(['cookbook/input-link.md', 'reference/manifest.md', 'sdk-v1.md']);
  assert.deepEqual(resolveLink('../reference/manifest.md#settings', 'cookbook/input-link.md', set), { href: '../reference/manifest.html#settings' });
  assert.deepEqual(resolveLink('manifest.md', 'reference/manifest.md', set), { href: 'manifest.html' });
  assert.deepEqual(resolveLink('../sdk-v1.md', 'reference/manifest.md', set), { href: '../sdk-v1.html' });
  assert.deepEqual(resolveLink('diagrams/panel.drawio.svg', 'cookbook/input-link.md', set), { href: 'diagrams/panel.drawio.svg' });
  assert.deepEqual(resolveLink('https://example.org/x', 'sdk-v1.md', set), { href: 'https://example.org/x' });
  assert.deepEqual(resolveLink('#steps', 'sdk-v1.md', set), { href: '#steps' });
  assert.deepEqual(resolveLink('../../adr/0036-connection-tasks.md#x', 'reference/manifest.md', set), { repo: 'docs/adr/0036-connection-tasks.md' });
  assert.deepEqual(resolveLink('../for-agents.md', 'cookbook/input-link.md', set), { repo: 'docs/plugins/for-agents.md' });
  assert.deepEqual(resolveLink('../../../web/plugin-sdk/src/context.ts', 'reference/manifest.md', set), { repo: 'web/plugin-sdk/src/context.ts' });
});

test('headings get GitHub\'s anchors, repeats numbered, and raw HTML is shown as text', () => {
  const slug = slugger();
  assert.equal(slug('1. Declare the links'), '1-declare-the-links');
  assert.equal(slug('`ObjectWriter` (1.4.0)'), 'objectwriter-140');
  assert.equal(slug('Steps'), 'steps');
  assert.equal(slug('Steps'), 'steps-1');
  const html = renderer().render('# A `b` c\n\n<div>x</div> [ADR](../adr/0001.md) [page](b.md)\n', { page: 'a.md', pages: new Set(['a.md', 'b.md']), stack: [], repoLinks: [] });
  assert.match(html, /<h1 id="a-b-c">/);
  assert.match(html, /&lt;div&gt;x&lt;\/div&gt;/);
  assert.match(html, /<span class="repo" title="In the emcc repository: docs\/adr\/0001.md">ADR<\/span>/);
  assert.match(html, /<a href="b.html">page<\/a>/);
});

test('a whole build of docs/plugins/: every page, the diagrams and the index; every link and anchor in the kit resolves', () => {
  const out = mkdtempSync(join(tmpdir(), 'emc2-plugin-docs-'));
  try {
    const { pages } = buildPluginDocs(out, { version: '9.9.9' });
    assert.equal(pages, pageList().length);
    for (const { page } of pageList()) assert.ok(existsSync(join(out, htmlName(page))), page);
    assert.ok(existsSync(join(out, 'cookbook', 'diagrams', 'input-link.drawio.svg')));
    const files = [];
    const walk = (d) => { for (const f of readdirSync(d)) { const p = join(d, f); if (statSync(p).isDirectory()) walk(p); else if (p.endsWith('.html')) files.push(p); } };
    walk(out);
    const index = readFileSync(join(out, 'index.html'), 'utf8');
    assert.match(index, /emcc plugin SDK 9\.9\.9/);
    for (const f of files) {
      const html = readFileSync(f, 'utf8');
      assert.ok(!/<script/i.test(html), `${f}: no script`);
      assert.ok(!/(src|href)="\/\//.test(html) && !/<link [^>]*href="https?:/.test(html), `${f}: nothing loaded from the internet`);
      for (const [, href] of html.matchAll(/ (?:href|src)="([^"]+)"/g)) {
        if (/^[a-z]+:/i.test(href)) continue;
        const [path, anchor] = decodeURI(href).split('#');
        const target = path ? resolve(dirname(f), path) : f;
        assert.ok(existsSync(target), `${f}: ${href}`);
        if (anchor && target.endsWith('.html')) assert.ok(readFileSync(target, 'utf8').includes(` id="${anchor}"`), `${f}: ${href}`);
      }
    }
  } finally {
    rmSync(out, { recursive: true, force: true });
  }
});

test('the kit\'s readme points at docs/index.html', () => {
  const readme = kitReadme(sdkVersions());
  assert.ok(readme.includes('`docs/index.html`'));
  assert.ok(!readme.includes('repository\'s\n`docs/plugins/`'));
});
