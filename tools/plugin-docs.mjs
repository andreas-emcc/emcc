// The plugin documentation as HTML for the SDK kit (owner, 2026-12-01; ALN A, ALO A): the pages of docs/plugins/ meant
// for a third party's plugin developer, rendered with markdown-it (dev-only, MIT), offline, one HTML file per page, with
// an index. Left out: the briefs of emcc's own plugins, the notes for emcc's own agents and the old SDK v0 design.
// A link to another page of the set points at its HTML; a link into the rest of the repository (an ADR, a source file)
// becomes the repository path as text, since the kit holds no copy of it. Raw HTML in the Markdown is shown as text.
// Usage: node tools/plugin-docs.mjs [--out <folder>]; tools/sdk-kit.mjs calls buildPluginDocs into the kit's docs/.
import { cpSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { dirname, join, posix } from 'node:path';
import { pathToFileURL } from 'node:url';
import MarkdownIt from 'markdown-it';
import { root } from './lib.mjs';

export const DOCS = join(root, 'docs', 'plugins');

/** The page set, relative to docs/plugins/, in the index's order: [section, pages]. A folder entry takes its *.md, README first. */
export const SECTIONS = [
  ['Start here', ['cookbook/README.md', 'reference/README.md']],
  ['Guides', ['design-pattern.md', 'sdk-v1.md', 'in-out/playbook.md']],
  ['Cookbook', ['cookbook/']],
  ['Reference', ['reference/']],
];
/** Other files the pages show (the cookbook's diagrams), copied as they are. */
export const ASSETS = ['cookbook/diagrams'];

/** The pages of SECTIONS, each once, in order: [{ section, page }]. */
export function pageList(docs = DOCS) {
  const seen = new Set();
  const out = [];
  for (const [section, entries] of SECTIONS) {
    for (const entry of entries) {
      const pages = entry.endsWith('/')
        ? readdirSync(join(docs, entry)).filter((f) => f.endsWith('.md')).sort((a, b) => (a === 'README.md' ? -1 : b === 'README.md' ? 1 : a.localeCompare(b))).map((f) => entry + f)
        : [entry];
      for (const page of pages) {
        if (seen.has(page)) continue;
        if (!existsSync(join(docs, page))) throw new Error(`plugin docs: no docs/plugins/${page}`);
        seen.add(page);
        out.push({ section, page });
      }
    }
  }
  return out;
}

export const htmlName = (page) => page.replace(/\.md$/, '.html');

/** GitHub's heading anchor: lower case, punctuation dropped, spaces to hyphens; repeats get -1, -2, ... */
export function slugger() {
  const used = new Map();
  return (text) => {
    const base = text.toLowerCase().trim().replace(/[^\p{L}\p{N}\s_-]/gu, '').replace(/\s/g, '-');
    const n = used.get(base) ?? 0;
    used.set(base, n + 1);
    return n === 0 ? base : `${base}-${n}`;
  };
}

/**
 * Where a link of `page` goes in the kit: { href } for a page of the set, an asset or the web (an anchor kept), or
 * { repo } with the repository path for anything else in the repository.
 */
export function resolveLink(href, page, pages, assets = ASSETS) {
  if (/^[a-z][a-z0-9+.-]*:/i.test(href) || href.startsWith('#')) return { href };
  const [path, anchor] = href.split('#');
  const target = posix.normalize(posix.join(posix.dirname(page), decodeURI(path)));
  const hash = anchor === undefined ? '' : `#${anchor}`;
  if (pages.has(target)) return { href: `${encodeURI(posix.relative(posix.dirname(page), htmlName(target)) || posix.basename(htmlName(target)))}${hash}` };
  if (assets.some((a) => target === a || target.startsWith(`${a}/`))) return { href };
  return { repo: posix.normalize(posix.join('docs/plugins', target)) };
}

/** A markdown-it with the kit's links and heading anchors. */
export function renderer() {
  const md = new MarkdownIt({ html: false, linkify: false, typographer: false });
  md.core.ruler.push('emc2_anchors', (state) => {
    const slug = slugger();
    state.tokens.forEach((token, i) => {
      if (token.type !== 'heading_open') return;
      const inline = state.tokens[i + 1];
      const text = (inline.children ?? []).filter((c) => c.type === 'text' || c.type === 'code_inline').map((c) => c.content).join('');
      token.attrSet('id', slug(text));
    });
  });
  const defaultOpen = md.renderer.rules.link_open ?? ((tokens, i, options, env, self) => self.renderToken(tokens, i, options));
  const defaultClose = md.renderer.rules.link_close ?? ((tokens, i, options, env, self) => self.renderToken(tokens, i, options));
  md.renderer.rules.link_open = (tokens, i, options, env, self) => {
    const where = resolveLink(tokens[i].attrGet('href'), env.page, env.pages);
    env.stack.push(where.repo !== undefined);
    if (where.repo !== undefined) {
      env.repoLinks.push(where.repo);
      return `<span class="repo" title="In the emcc repository: ${md.utils.escapeHtml(where.repo)}">`;
    }
    tokens[i].attrSet('href', where.href);
    return defaultOpen(tokens, i, options, env, self);
  };
  md.renderer.rules.link_close = (tokens, i, options, env, self) => (env.stack.pop()
    ? '</span>' : defaultClose(tokens, i, options, env, self));
  return md;
}

const CSS = `
:root { color-scheme: light dark; --bg: #fff; --fg: #1b1b1b; --muted: #5c5c5c; --line: #d8d8d8; --code: #f3f3f3; --link: #b84a00; }
@media (prefers-color-scheme: dark) { :root { --bg: #141414; --fg: #e8e8e8; --muted: #a8a8a8; --line: #3a3a3a; --code: #222; --link: #ff9a4d; } }
body { background: var(--bg); color: var(--fg); font: 16px/1.55 system-ui, -apple-system, "Segoe UI", sans-serif; margin: 0; }
main { max-width: 60rem; margin: 0 auto; padding: 1.5rem 1rem 4rem; }
header.kit { border-bottom: 1px solid var(--line); padding: .6rem 1rem; font-size: .9rem; color: var(--muted); }
header.kit a { color: var(--link); }
a { color: var(--link); }
h1, h2, h3, h4 { line-height: 1.25; margin-top: 1.8em; }
h1 { margin-top: .5em; }
code, pre { font-family: ui-monospace, Consolas, "Cascadia Mono", monospace; font-size: .9em; }
code { background: var(--code); padding: .1em .3em; border-radius: 3px; }
pre { background: var(--code); padding: .8rem 1rem; overflow-x: auto; border-radius: 4px; }
pre code { background: none; padding: 0; }
table { border-collapse: collapse; display: block; overflow-x: auto; margin: 1rem 0; }
th, td { border: 1px solid var(--line); padding: .35rem .6rem; text-align: left; vertical-align: top; }
img { max-width: 100%; height: auto; background: #fff; }
blockquote { border-left: 3px solid var(--line); margin: 1rem 0; padding: 0 1rem; color: var(--muted); }
.repo { border-bottom: 1px dotted var(--muted); }
footer { color: var(--muted); font-size: .85rem; border-top: 1px solid var(--line); margin-top: 3rem; padding-top: 1rem; }
`;

const escape = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
export const pageTitle = (markdown, page) => markdown.match(/^#\s+(.+)$/m)?.[1].replace(/`/g, '').trim() ?? page;

function shell({ title, body, depth, version }) {
  const up = depth === 0 ? '' : '../'.repeat(depth);
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${escape(title)} – emcc plugin SDK ${escape(version)}</title>
<style>${CSS}</style>
</head>
<body>
<header class="kit"><a href="${up}index.html">emcc plugin SDK ${escape(version)}: documentation</a></header>
<main>
${body}
<footer>From the emcc repository's <code>docs/plugins/</code>, for SDK ${escape(version)}. Underlined grey text names a file in the emcc repository that this kit does not hold.</footer>
</main>
</body>
</html>
`;
}

/** Renders the page set into outDir (made afresh): one HTML file per page, the assets and index.html. Returns the counts. */
export function buildPluginDocs(outDir, { version, docs = DOCS } = {}) {
  const list = pageList(docs);
  const pages = new Set(list.map((p) => p.page));
  const md = renderer();
  rmSync(outDir, { recursive: true, force: true });
  mkdirSync(outDir, { recursive: true });
  const titles = {};
  let repoLinks = 0;
  for (const { page } of list) {
    const markdown = readFileSync(join(docs, page), 'utf8');
    titles[page] = pageTitle(markdown, page);
    const env = { page, pages, stack: [], repoLinks: [] };
    const body = md.render(markdown, env);
    repoLinks += env.repoLinks.length;
    const to = join(outDir, htmlName(page));
    mkdirSync(dirname(to), { recursive: true });
    writeFileSync(to, shell({ title: titles[page], body, depth: page.split('/').length - 1, version }));
  }
  for (const asset of ASSETS) cpSync(join(docs, asset), join(outDir, asset), { recursive: true });
  const sections = SECTIONS.map(([section]) => {
    const items = list.filter((p) => p.section === section)
      .map((p) => `<li><a href="${encodeURI(htmlName(p.page))}">${escape(titles[p.page])}</a></li>`).join('\n');
    return `<h2>${escape(section)}</h2>\n<ul>\n${items}\n</ul>`;
  }).join('\n');
  writeFileSync(join(outDir, 'index.html'), shell({
    title: 'Plugin documentation', depth: 0, version,
    body: `<h1>emcc plugin documentation</h1>\n<p>How to write a plugin for emcc with this SDK kit: start with the cookbook's recipes, and look things up in the reference.</p>\n${sections}`,
  }));
  return { pages: list.length, repoLinks };
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const at = process.argv.indexOf('--out');
  const out = at > 0 ? process.argv[at + 1] : join(root, 'build', 'plugin-docs');
  const version = JSON.parse(readFileSync(join(root, 'web', 'plugin-sdk', 'package.json'), 'utf8')).version;
  const { pages, repoLinks } = buildPluginDocs(out, { version });
  console.log(`Plugin docs: ${out} (${pages} pages, ${repoLinks} links into the repository shown as paths)`);
}
