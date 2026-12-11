"use strict";
// Builds the emcc manuals:
//   the User Manual              documents/manual/src/*.md    -> documents/manual/html/
//   the Administrators Manual    documents/manual/admin/*.md  -> documents/manual/html/admin/
//
//   npm install
//   npm run build
//
// One Markdown file per chapter, named NN-MM-name.md:
//   NN = the part (01..89 are numbered parts, 90 and up are appendices),
//   MM = the chapter inside the part (00 is the part's own introduction).
// Chapters are plain Markdown (no HTML inside). Images are images/<name>.png in the book's own folder (the
// Administrators Manual may also use a picture of the User Manual: ../src/images/<name>.png). Links between chapters of
// one book name the file, e.g. [Layers](03-11-layers.md#locking); a link to the other book names the other folder,
// e.g. [Settings files](../admin/03-01-settings-files.md#emcc-properties) from the User Manual.
// The build fails on a broken link (to a chapter or to a heading), a missing image, an image without alt text, HTML in a
// chapter, a generated table that has a problem, or a file name that does not follow the pattern. Never edit html/ by hand.
//
// Part 7 of the User Manual holds the task guides. Besides being part of the manual, the build writes them as a document of
// their own, html/task-guides.html (npm run pdf makes pdf/emcc-task-guides.pdf from it).
// A line %%name%% in a chapter is a generated table (generate.js).

const fs = require("fs");
const path = require("path");
const { execFileSync } = require("child_process");
const MarkdownIt = require("markdown-it");
const { expand } = require("./generate.js");

const SRC = __dirname;
const MANUAL = path.resolve(SRC, "..");
const OUT = path.resolve(MANUAL, "html");
const manual = JSON.parse(fs.readFileSync(path.join(SRC, "manual.json"), "utf8"));
const errors = [];
const warnings = [];
const fail = (where, msg) => errors.push(`${where}: ${msg}`);

// ---------- git stamp ----------
function git(...args) {
  try {
    return execFileSync("git", args, { cwd: SRC, encoding: "utf8" }).trim();
  } catch {
    return "";
  }
}
const commit = git("rev-parse", "--short", "HEAD") || "unknown";
const dirty = git("status", "--porcelain", "--", MANUAL) !== "";
const stamp = `${commit}${dirty ? " (with uncommitted changes)" : ""}`;

// ---------- the books ----------
const APPENDIX_FROM = 90;
const NAME = /^(\d\d)-(\d\d)-([a-z0-9-]+)\.md$/;
const slug = (s) => s.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "") || "section";
const esc = (s) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

const BOOKS = [
  { id: "user", dir: SRC, out: OUT, rel: "", title: manual.title, shortTitle: "User Manual", startImage: "images/view-overview.png", startAlt: "The View workspace: the map in the middle, with the left, right and bottom panes around it", startCaption: "The View workspace, where you work with the map.", pdfName: "emcc-user-manual.pdf", otherRel: "admin/" },
  { id: "admin", dir: path.join(MANUAL, "admin"), out: path.join(OUT, "admin"), rel: "admin/", title: manual.adminTitle, shortTitle: "Administrators Manual", startImage: null, pdfName: "emcc-administrators-manual.pdf", otherRel: "../" },
].filter((b) => fs.existsSync(b.dir));
const bookOfDir = new Map(BOOKS.map((b) => [path.resolve(b.dir), b]));
const other = (b) => BOOKS.find((x) => x !== b);

function loadBook(b) {
  b.chapters = [];
  const files = fs.readdirSync(b.dir).filter((f) => f.endsWith(".md") && f !== "README.md").sort();
  for (const f of files) {
    const m = NAME.exec(f);
    if (!m) {
      fail(`${b.id}/${f}`, "name must be NN-MM-name.md (lower case, digits and hyphens)");
      continue;
    }
    const raw = fs.readFileSync(path.join(b.dir, f), "utf8");
    b.chapters.push({ book: b, file: f, part: Number(m[1]), sub: Number(m[2]), page: f.replace(/\.md$/, ".html"), text: expand(raw, b.dir, errors, `${b.id}/${f}`) });
  }
  // A draft mark, [CHECK: ...], is text that waits for the running release. The build counts them, so that none is left at a release.
  for (const c of b.chapters) {
    const n = (c.text.match(/\[CHECK[:\]]/g) || []).length;
    if (n) warnings.push(`${b.id}/${c.file}: ${n} mark(s) [CHECK] still to check against the release`);
  }
  // Labels: "3", "3.2"; appendices "A", "A.1" ... by the order of their part numbers.
  b.partNumbers = [...new Set(b.chapters.map((c) => c.part))];
  const seen = new Set();
  for (const c of b.chapters) {
    const key = `${c.part}-${c.sub}`;
    if (seen.has(key)) fail(`${b.id}/${c.file}`, `another file has the number ${key}`);
    seen.add(key);
  }
  for (const p of b.partNumbers) if (!b.chapters.some((c) => c.part === p && c.sub === 0)) fail(`${b.id} part ${p}`, "has no NN-00 introduction file");
  const appendixLetters = b.partNumbers.filter((p) => p >= APPENDIX_FROM);
  for (const c of b.chapters) {
    if (c.part < APPENDIX_FROM) {
      c.label = c.sub === 0 ? `${c.part}` : `${c.part}.${c.sub}`;
      c.kind = c.sub === 0 ? "Part" : "Chapter";
    } else {
      const letter = String.fromCharCode(65 + appendixLetters.indexOf(c.part));
      c.label = c.sub === 0 ? letter : `${letter}.${c.sub}`;
      c.kind = c.sub === 0 ? "Appendix" : "Chapter";
    }
  }
  b.byFile = new Map(b.chapters.map((c) => [c.file, c]));
  b.usedImages = new Map(); // published path -> source file
}
BOOKS.forEach(loadBook);

// Resolves a link's target (a file name, or ../<other folder>/<file>) to a chapter of some book.
function resolveChapter(b, file) {
  if (!file.includes("/")) return b.byFile.get(file) ? { book: b, chapter: b.byFile.get(file) } : null;
  const full = path.resolve(b.dir, file);
  const tb = bookOfDir.get(path.dirname(full));
  const ch = tb?.byFile.get(path.basename(full));
  return ch ? { book: tb, chapter: ch } : null;
}

// ---------- markdown ----------
function makeParser(b, chapter) {
  const md = new MarkdownIt({ html: false, linkify: false, typographer: false });

  // Heading ids, and the chapter's own title and outline.
  md.core.ruler.push("emc2_headings", (state) => {
    const used = new Set();
    const toks = state.tokens;
    for (let i = 0; i < toks.length; i++) {
      if (toks[i].type !== "heading_open") continue;
      const level = Number(toks[i].tag.slice(1));
      const text = toks[i + 1].children.map((t) => (t.type === "text" || t.type === "code_inline" ? t.content : "")).join("");
      let id = slug(text);
      for (let n = 2; used.has(id); n++) id = `${slug(text)}-${n}`;
      used.add(id);
      toks[i].attrSet("id", id);
      if (level === 1) {
        if (chapter.title) fail(`${b.id}/${chapter.file}`, "more than one H1");
        chapter.title = text;
        chapter.h1id = id;
      } else if (level === 2) {
        chapter.outline.push({ id, text });
      }
    }
    // Plain Markdown only: raw HTML would not survive a PDF or a Markdown output.
    for (const t of toks) {
      if (t.type === "inline") {
        for (const c of t.children) if (c.type === "text" && /<\/?[a-zA-Z]/.test(c.content)) fail(`${b.id}/${chapter.file}`, `HTML inside a chapter: "${c.content.trim().slice(0, 40)}"`);
      }
    }
  });

  // A paragraph with only an image becomes a figure; the image's title is its caption.
  md.core.ruler.push("emc2_figures", (state) => {
    const toks = state.tokens;
    for (let i = 0; i + 2 < toks.length; i++) {
      if (toks[i].type === "paragraph_open" && toks[i + 1].type === "inline" && toks[i + 1].children.length === 1 && toks[i + 1].children[0].type === "image") {
        toks[i].tag = "figure";
        toks[i + 2].tag = "figure";
        const img = toks[i + 1].children[0];
        const title = img.attrGet("title");
        if (title) {
          img.attrs = img.attrs.filter((a) => a[0] !== "title");
          const cap = new state.Token("html_inline", "", 0);
          cap.content = `<figcaption>${esc(title)}</figcaption>`;
          toks[i + 1].children.push(cap);
        }
      }
    }
  });

  const defaultImage = md.renderer.rules.image;
  md.renderer.rules.image = (tokens, idx, options, env, self) => {
    const t = tokens[idx];
    const src = t.attrGet("src");
    const alt = t.content;
    const where = `${b.id}/${chapter.file}`;
    if (!alt.trim()) fail(where, `image ${src} has no alt text`);
    let m;
    if ((m = /^images\/([a-z0-9._-]+\.(?:png|svg|jpg))$/.exec(src))) {
      const file = path.join(b.dir, src);
      if (!fs.existsSync(file)) fail(where, `image ${src} does not exist`);
      else b.usedImages.set(src, file);
    } else if (b.id === "admin" && (m = /^\.\.\/src\/images\/([a-z0-9._-]+\.(?:png|svg|jpg))$/.exec(src))) {
      const file = path.join(SRC, "images", m[1]);
      if (!fs.existsSync(file)) fail(where, `image ${src} does not exist`);
      else {
        b.usedImages.set(`images/${m[1]}`, file);
        t.attrSet("src", `images/${m[1]}`);
      }
    } else fail(where, `image ${src}: must be images/<name>.png`);
    t.attrSet("loading", "lazy");
    return defaultImage(tokens, idx, options, env, self);
  };

  // Links to other chapters: NN-MM-name.md#id -> NN-MM-name.html#id; checked. A link to the other book keeps its label for the printed version.
  const defaultLink = md.renderer.rules.link_open || ((tokens, idx, options, env, self) => self.renderToken(tokens, idx, options));
  md.renderer.rules.link_open = (tokens, idx, options, env, self) => {
    const t = tokens[idx];
    const href = t.attrGet("href") || "";
    const where = `${b.id}/${chapter.file}`;
    if (/^https?:/.test(href)) {
      t.attrSet("rel", "noopener");
    } else if (href.startsWith("#")) {
      chapter.anchorLinks.push(href.slice(1));
    } else {
      const [file, frag] = href.split("#");
      const target = resolveChapter(b, file);
      if (!target) fail(where, `link to ${href}: no such chapter`);
      else {
        const crossBook = target.book !== b;
        t.attrSet("href", (crossBook ? b.otherRel : "") + target.chapter.page + (frag ? `#${frag}` : ""));
        if (crossBook) t.attrSet("data-xbook", `${target.book.shortTitle} ${target.chapter.kind.toLowerCase()} ${target.chapter.label}`);
        chapter.crossLinks.push({ target: target.chapter, frag, where, href });
      }
    }
    return defaultLink(tokens, idx, options, env, self);
  };

  // Tables scroll sideways on a narrow screen instead of widening the page.
  md.renderer.rules.table_open = () => '<div class="table-wrap"><table>\n';
  md.renderer.rules.table_close = () => "</table></div>\n";
  return md;
}

function renderBook(b) {
  b.ids = new Map(); // chapter -> Set of heading ids
  for (const c of b.chapters) {
    c.outline = [];
    c.anchorLinks = [];
    c.crossLinks = [];
    c.title = "";
    c.body = makeParser(b, c).render(c.text);
    if (!c.title) fail(`${b.id}/${c.file}`, "has no H1 title");
    c.stub = /^Not written yet\.$/m.test(c.text);
    // Headings of level 3 and below can be link targets too: collect every id from the HTML.
    c.ids = new Set([...c.body.matchAll(/ id="([^"]+)"/g)].map((m) => m[1]));
  }
}
BOOKS.forEach(renderBook);
for (const b of BOOKS) {
  for (const c of b.chapters) {
    for (const a of c.anchorLinks) if (!c.ids.has(a)) fail(`${b.id}/${c.file}`, `link to #${a}: no such heading in this chapter`);
    for (const l of c.crossLinks) if (l.frag && !l.target.ids.has(l.frag)) fail(l.where, `link to ${l.href}: no such heading`);
  }
}

// ---------- pages ----------
const title = (c) => `${c.label} ${c.title}`;
const GUIDE_PART = 7;

function structure(b) {
  b.parts = b.partNumbers.map((p) => ({ intro: b.chapters.find((c) => c.part === p && c.sub === 0), subs: b.chapters.filter((c) => c.part === p && c.sub > 0) }));
  b.guideChapters = b.id === "user" ? b.chapters.filter((c) => c.part === GUIDE_PART) : [];
}
BOOKS.forEach(structure);

function navHtml(b, current) {
  let h = '<nav class="toc" id="book-contents" aria-label="Contents">\n<p class="toc-home"><a href="index.html"' + (current === null ? ' aria-current="page"' : "") + ">" + esc(b.title) + "</a></p>\n<ol class=\"parts\">\n";
  for (const p of b.parts) {
    const open = current && current.part === p.intro.part;
    h += `<li class="part"><details${open ? " open" : ""}><summary><a href="${p.intro.page}"${current === p.intro ? ' aria-current="page"' : ""}>${esc(title(p.intro))}</a></summary>\n<ol>\n`;
    for (const s of p.subs) {
      h += `<li><a href="${s.page}"${current === s ? ' aria-current="page"' : ""}>${esc(title(s))}</a>`;
      if (current === s && s.outline.length) {
        h += '<ol class="outline">' + s.outline.map((o) => `<li><a href="#${o.id}">${esc(o.text)}</a></li>`).join("") + "</ol>";
      }
      h += "</li>\n";
    }
    h += "</ol></details></li>\n";
  }
  return h + "</ol>\n</nav>";
}

function page(b, { pageTitle, current, body, prev, next }) {
  const link = (c, cls, word) => (c ? `<a class="${cls}" href="${c.page}" rel="${cls}"><span>${word}</span> ${esc(title(c))}</a>` : "<span></span>");
  const o = other(b);
  const otherLink = o ? `<a class="other-book" href="${b.otherRel}index.html">${esc(o.shortTitle)}</a>` : "";
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(pageTitle)} – ${esc(b.title)}</title>
<link rel="stylesheet" href="style.css">
</head>
<body>
<a class="skip" href="#content">Skip to the content</a>
<header class="site"><a href="index.html">${esc(b.title)}</a><a class="to-toc" href="#book-contents">Contents</a>${otherLink}<span>${esc(manual.release)}</span></header>
<div class="layout">
${navHtml(b, current)}
<main id="content">
${body}
<div class="pager">${link(prev, "prev", "Previous")}${link(next, "next", "Next")}</div>
</main>
</div>
<footer class="site">${esc(b.title)} for ${esc(manual.release)} · built from commit ${esc(stamp)} · Apache License 2.0</footer>
</body>
</html>
`;
}

// The picture of the View workspace on the first page and the cover, so that the reader sees at once what the manual is about.
function startFigure(b) {
  if (!b.startImage) return "";
  if (!fs.existsSync(path.join(b.dir, b.startImage))) fail("build.js", `${b.startImage} does not exist`);
  b.usedImages.set(b.startImage, path.join(b.dir, b.startImage));
  return `<figure><img src="${b.startImage}" alt="${esc(b.startAlt)}"><figcaption>${esc(b.startCaption)}</figcaption></figure>\n`;
}
BOOKS.forEach((b) => (b.startFigure = startFigure(b)));

function indexBody(b) {
  let h = `<h1>${esc(b.title)}</h1>\n<p class="release">Describes emcc ${esc(manual.release)}${manual.releaseZip ? " (" + esc(manual.releaseZip) + ")" : ""}.<br>Built from commit ${esc(stamp)}.</p>\n${b.startFigure}<h2>Contents</h2>\n<ol class="parts big">\n`;
  for (const p of b.parts) {
    h += `<li><a href="${p.intro.page}">${esc(title(p.intro))}</a>`;
    if (p.subs.length) h += "<ol>" + p.subs.map((s) => `<li><a href="${s.page}">${esc(title(s))}</a></li>`).join("") + "</ol>";
    h += "</li>\n";
  }
  h += "</ol>\n";
  if (b.guideChapters.length) h += `<p>The task guides, part ${GUIDE_PART}, are also one document of their own: <a href="task-guides.html">${esc(manual.guidesTitle)}</a>.</p>\n`;
  const o = other(b);
  if (o) h += `<p>The ${esc(o.shortTitle)} is the other book of emcc: <a href="${b.otherRel}index.html">${esc(o.title)}</a>.</p>\n`;
  return h;
}

// Part introductions list their chapters, so the reader sees the way on.
function chapterBody(b, c) {
  let body = c.body;
  const p = b.parts.find((x) => x.intro.part === c.part);
  if (c.sub === 0 && p.subs.length && !body.includes(' id="in-this-part"')) {
    body += `<h2 id="in-this-part">In this part</h2>\n<ul>` + p.subs.map((s) => `<li><a href="${s.page}">${esc(title(s))}</a></li>`).join("") + "</ul>\n";
  }
  // Number the H1.
  return body.replace(/<h1 id="([^"]+)">/, (m, id) => `<h1 id="${id}"><span class="num">${esc(c.kind)} ${esc(c.label)}</span> `);
}

// A link to the other book cannot work inside a PDF or in a document that is moved: the print version says where to look instead.
const printLinks = (html) => html.replace(/<a href="[^"]*" data-xbook="([^"]*)">([\s\S]*?)<\/a>/g, (m, label, text) => `${text} (${label})`);

if (errors.length) {
  console.error(`The manual does not build (${errors.length} problem${errors.length === 1 ? "" : "s"}):`);
  for (const e of errors) console.error("  " + e);
  process.exit(1);
}

// ---------- write ----------
if (OUT !== path.resolve(MANUAL, "html")) throw new Error("unexpected output folder");
fs.rmSync(OUT, { recursive: true, force: true });

// One page for printing (manual.html), the source of the PDF: every chapter goes into one document. Heading ids get the chapter's
// name in front, and links between chapters become links inside the document.
function printable(b) {
  const prefix = (c) => c.file.replace(/\.md$/, "");
  const inDoc = (c, html) =>
    printLinks(html)
      .replace(/ id="([^"]+)"/g, (m, id) => ` id="${prefix(c)}--${id}"`)
      .replace(/ href="#([^"]+)"/g, (m, id) => ` href="#${prefix(c)}--${id}"`)
      .replace(/ href="(\d\d-\d\d-[a-z0-9-]+)\.html(?:#([^"]+))?"/g, (m, name, frag) => {
        const target = b.byFile.get(`${name}.md`);
        return ` href="#${name}--${frag || target.h1id}"`;
      });
  let toc = '<ol class="parts big">\n';
  for (const p of b.parts) {
    toc += `<li><a href="#${prefix(p.intro)}">${esc(title(p.intro))}</a>`;
    if (p.subs.length) toc += "<ol>" + p.subs.map((s) => `<li><a href="#${prefix(s)}">${esc(title(s))}</a></li>`).join("") + "</ol>";
    toc += "</li>\n";
  }
  toc += "</ol>\n";
  const sections = b.chapters.map((c) => `<section class="chapter${c.sub === 0 ? " part-intro" : ""}" id="${prefix(c)}">\n${inDoc(c, chapterBody(b, c))}</section>\n`).join("");
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<title>${esc(b.title)} – ${esc(manual.release)}</title>
<link rel="stylesheet" href="style.css">
</head>
<body class="print-doc">
<section class="cover">
<h1>${esc(b.title)}</h1>
<p class="release">Describes emcc ${esc(manual.release)}<br>${manual.releaseZip ? esc(manual.releaseZip) + "<br>" : ""}Built from commit ${esc(stamp)}</p>
${b.startFigure}</section>
<section class="contents">
<h2>Contents</h2>
${toc}</section>
${sections}</body>
</html>
`;
}

// The task guides (part 7) as a document of their own: task-guides.html. The same chapters, in one page with its own contents. A link to
// a chapter of another part stays a link to that chapter's page, which is next to this file in the manual's folder; the PDF turns it into the chapter's number.
function taskGuides(b) {
  const prefix = (c) => c.file.replace(/\.md$/, "");
  const inDoc = (c, html) =>
    printLinks(html)
      .replace(/ id="([^"]+)"/g, (m, id) => ` id="${prefix(c)}--${id}"`)
      .replace(/ href="#([^"]+)"/g, (m, id) => ` href="#${prefix(c)}--${id}"`)
      .replace(/ href="(\d\d-\d\d-[a-z0-9-]+)\.html(?:#([^"]+))?"/g, (m, name, frag) => {
        const target = b.byFile.get(`${name}.md`);
        if (target.part !== GUIDE_PART) return m;
        return ` href="#${name}--${frag || target.h1id}"`;
      });
  const subs = b.guideChapters.filter((c) => c.sub > 0);
  let toc = '<ol class="parts big">\n';
  toc += subs.map((s) => `<li><a href="#${prefix(s)}">${esc(title(s))}</a></li>`).join("\n");
  toc += "\n</ol>\n";
  const sections = b.guideChapters.map((c) => `<section class="chapter${c.sub === 0 ? " part-intro" : ""}" id="${prefix(c)}">\n${inDoc(c, chapterBody(b, c))}</section>\n`).join("");
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(manual.guidesTitle)} – ${esc(manual.release)}</title>
<link rel="stylesheet" href="style.css">
</head>
<body class="print-doc">
<section class="cover">
<h1>${esc(manual.guidesTitle)}</h1>
<p class="release">Describes emcc ${esc(manual.release)}<br>Part ${GUIDE_PART} of the ${esc(b.title)}, as a document of their own<br>Built from commit ${esc(stamp)}</p>
</section>
<section class="contents">
<h2>Contents</h2>
${toc}</section>
${sections}</body>
</html>
`;
}

for (const b of BOOKS) {
  fs.mkdirSync(path.join(b.out, "images"), { recursive: true });
  fs.copyFileSync(path.join(SRC, "theme", "style.css"), path.join(b.out, "style.css"));
  for (const [published, file] of b.usedImages) fs.copyFileSync(file, path.join(b.out, published));
  fs.writeFileSync(path.join(b.out, "index.html"), page(b, { pageTitle: "Contents", current: null, body: indexBody(b), prev: null, next: b.chapters[0] }));
  b.chapters.forEach((c, i) => {
    fs.writeFileSync(path.join(b.out, c.page), page(b, { pageTitle: c.title, current: c, body: chapterBody(b, c), prev: b.chapters[i - 1] || null, next: b.chapters[i + 1] || null }));
  });
  fs.writeFileSync(path.join(b.out, "manual.html"), printable(b));
  if (b.guideChapters.length) fs.writeFileSync(path.join(b.out, "task-guides.html"), taskGuides(b));
}

for (const b of BOOKS) {
  const stubs = b.chapters.filter((c) => c.stub);
  console.log(`Built ${b.title}: ${b.chapters.length} chapters and ${b.usedImages.size} images into documents/manual/html/${b.rel} (release ${manual.release}, commit ${stamp})${b.guideChapters.length ? "; the task guides are also task-guides.html" : ""}.`);
  console.log(`${b.chapters.length - stubs.length} written, ${stubs.length} not written yet.`);
  if (process.argv.includes("--stubs")) for (const s of stubs) console.log("  not written: " + s.file);
}
for (const w of warnings) console.warn("warning: " + w);
