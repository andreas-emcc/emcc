// Takes pictures of the Monitor for the Administrators Manual from a running emcc (started from a release, without login).
//
//   node shots.mjs <url> <picture>=<what> [<picture>=<what> ...]
//
//   <picture>  the file name without .png; the picture goes to images/<picture>.png
//   <what>     tiles            the nine cards of the Core
//              tile:<label>     one card, for example tile:HTTPS or tile:OpenTelemetry
//              section:<title>  a section of the page by its heading, for example section:TLS credentials
//              row:<text>       the row of the plugin table whose text has <text>, with its opened detail if it is open
//              problems         the plugin table on the tab Problems
//              plugins          the plugin table on the tab All
//              certificates     Settings, Certificates: the whole list (the entry's own section)
//              certificate:<text>  the same with the certificate chosen whose row has <text>, and its details below the list.
//                               <text> may be "row text|details first line"; the row is the first whose text has the part before "|"
//
// The Administrators Manual's pictures show what an administrator can provoke on purpose in a release (a link to a port where nobody listens,
// a certificate that has expired, a plugin with a broken manifest); the manual's chapter 6.2 says how each was provoked.
// The picture's look is the installation's default, light, 1336 px wide. It uses the Playwright that the User Manual's pictures use.

import { chromium } from "../src/node_modules/playwright-core/index.mjs";
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const IMG = path.join(HERE, "images");
const [base, ...wanted] = process.argv.slice(2);
if (!base || !wanted.length) {
  console.error("usage: node shots.mjs <url> <picture>=<what> ...");
  process.exit(2);
}
fs.mkdirSync(IMG, { recursive: true });

const W = 1336;
const browser = await chromium.launch();
const ctx = await browser.newContext({ viewport: { width: W, height: 2400 }, colorScheme: "light", deviceScaleFactor: 1, ignoreHTTPSErrors: true });
const p = await ctx.newPage();
const failures = [];
await p.goto(base);
await p.waitForTimeout(1500);
const needsMonitor = wanted.some((w) => !/=certificates?(:|$)/.test(w));
if (needsMonitor) {
  await p.getByRole("tab", { name: "Monitor" }).click();
  await p.waitForTimeout(6000);
}
const mon = p.locator("section.other-view:visible").last();
// Settings, Certificates (M11, owner AQI): opened once, on its own
let certificatesOpen = false;
async function openCertificates() {
  if (certificatesOpen) return;
  await p.getByRole("tab", { name: "Settings" }).click();
  await p.waitForTimeout(800);
  await p.locator(".settings-list [role=tab]").filter({ has: p.getByText("Certificates", { exact: true }) }).first().click();
  await p.waitForTimeout(1500);
  certificatesOpen = true;
}

const pad = (b, n) => ({ x: Math.max(0, b.x - n), y: Math.max(0, b.y - n), width: b.width + 2 * n, height: b.height + 2 * n });
async function boxOf(loc) {
  const b = await loc.boundingBox();
  if (!b) throw new Error("not visible");
  return b;
}
for (const w of wanted) {
  const [name, what] = [w.slice(0, w.indexOf("=")), w.slice(w.indexOf("=") + 1)];
  try {
    let box;
    if (what === "tiles") box = await boxOf(mon.locator(".monitor-tiles").first());
    else if (what.startsWith("tile:")) box = await boxOf(mon.locator(".monitor-tile").filter({ hasText: what.slice(5) }).first());
    else if (what.startsWith("section:")) box = await boxOf(mon.locator("section.monitor-card").filter({ has: p.getByRole("heading", { name: what.slice(8), exact: true }) }).first());
    else if (what.startsWith("row:")) {
      const row = mon.locator("tr").filter({ hasText: what.slice(4) }).first();
      const rb = await boxOf(row);
      const next = row.locator("xpath=following-sibling::tr[1]");
      box = rb;
      if (await next.locator(".monitor-detail, td[colspan]").count()) {
        const nb = await boxOf(next);
        box = { x: rb.x, y: rb.y, width: Math.max(rb.width, nb.width), height: nb.y + nb.height - rb.y };
      }
    } else if (what === "certificates" || what.startsWith("certificate:")) {
      await openCertificates();
      const sec = p.locator("section.settings-certificates").first();
      if (what.startsWith("certificate:")) {
        const [rowText, placeText] = what.slice(12).split("|");
        let row = sec.locator("tbody tr").filter({ hasText: rowText });
        if (placeText) row = row.filter({ hasText: placeText });
        await row.first().getByRole("button").click();
        await p.waitForTimeout(500);
      } else if (await sec.locator("[aria-pressed=true]").count()) {
        await sec.locator("[aria-pressed=true]").first().click();
        await p.waitForTimeout(300);
      }
      box = await boxOf(sec);
    } else if (what === "problems" || what === "plugins") {
      await p.getByRole("tab", { name: what === "problems" ? /Problems/ : /^All/ }).click();
      await p.waitForTimeout(800);
      box = await boxOf(mon.locator("section.monitor-card").filter({ hasText: "Find a plugin" }).first());
    } else throw new Error("unknown kind " + what);
    await p.screenshot({ path: path.join(IMG, `${name}.png`), clip: pad(box, 6) });
    console.log("  shot", name);
  } catch (e) {
    failures.push(`${name}: ${String(e.message).split("\n")[0]}`);
    console.log("  FAILED", name, String(e.message).split("\n")[0]);
  }
}
await browser.close();
if (failures.length) {
  console.log("Failed: " + failures.join("; "));
  process.exit(1);
}
