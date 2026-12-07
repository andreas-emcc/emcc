"use strict";
// Tables that the Administrators Manual does not write by hand but reads from the project's own files,
// so that they cannot go out of date: a chapter has a line %%name%% where the table goes.
//
//   %%rights-table%%         every permission: ECore's (the SDK's Permissions class) and each plugin's (its plugin.json),
//                            with the text of admin/rights.json and the groups of the release's emcc.properties
//   %%plugins-table%%        every plugin: id, name, version, kind, category
//   %%plugin-connections%%   what each plugin may connect to (its manifest's connections and internet)
//
// The build fails when a permission has no entry in admin/rights.json, or an entry names no permission.

const fs = require("fs");
const path = require("path");

const REPO = path.resolve(__dirname, "..", "..", "..");
const cell = (s) => String(s ?? "").replace(/\s+/g, " ").replace(/\|/g, "\\|").trim();

function readJson(file) {
  return JSON.parse(fs.readFileSync(file, "utf8"));
}

// ECore's own permissions: the constants in the SDK's Permissions class, with their documentation comment.
function corePermissions() {
  const file = path.join(REPO, "server", "plugin-sdk", "api", "src", "main", "java", "dev", "emcc", "sdk", "Permissions.java");
  const text = fs.readFileSync(file, "utf8");
  const out = [];
  for (const m of text.matchAll(/\/\*\*\s*([^*]+?)\s*\*\/\s*public static final String [A-Z_]+ = "([^"]+)";/g)) {
    out.push({ id: m[2], doc: m[1].replace(/\s+/g, " ") });
  }
  return out;
}

// Every plugin's manifest (not the template, not the copies in web/dist).
function manifests() {
  const dir = path.join(REPO, "plugins");
  const out = [];
  for (const name of fs.readdirSync(dir).sort()) {
    if (name.startsWith("_")) continue;
    const f = path.join(dir, name, "plugin.json");
    if (fs.existsSync(f)) out.push(readJson(f));
  }
  return out;
}

// Which groups the release's settings file gives each permission.
function demoGroups() {
  const file = path.join(REPO, "server", "app", "src", "release", "settings", "emcc.properties");
  const groups = new Map();
  for (const line of fs.readFileSync(file, "utf8").split(/\r?\n/)) {
    const m = /^emc2\.login\.oidc\.permissions\[([^\]]+)\]=(.*)$/.exec(line.trim());
    if (m) groups.set(m[1], m[2].trim());
  }
  return groups;
}

function rightsTable(adminDir, problems) {
  const explFile = path.join(adminDir, "rights.json");
  const expl = fs.existsSync(explFile) ? readJson(explFile) : {};
  const plugins = manifests();
  const groups = demoGroups();
  const rows = new Map(); // id -> { id, parts: [..] }
  for (const c of corePermissions()) rows.set(c.id, { id: c.id, parts: ["ECore"], core: true });
  for (const p of plugins) {
    for (const id of p.permissions ?? []) {
      if (!rows.has(id)) rows.set(id, { id, parts: [] });
      const r = rows.get(id);
      if (!r.core && !r.parts.includes(p.name)) r.parts.push(p.name);
      // A plugin that checks a core permission is named too.
      if (r.core && !r.parts.includes(p.name)) r.parts.push(p.name);
    }
  }
  for (const id of rows.keys()) if (!expl[id]) problems.push(`admin/rights.json: the permission ${id} has no entry`);
  for (const id of Object.keys(expl)) if (!rows.has(id)) problems.push(`admin/rights.json: ${id} is no permission of ECore or of a plugin's manifest`);
  for (const id of groups.keys()) if (!rows.has(id)) problems.push(`the release's emcc.properties has a line for ${id}, which is no permission`);
  const order = [...rows.values()].sort((a, b) => (a.core === b.core ? a.id.localeCompare(b.id) : a.core ? -1 : 1));
  let t = "| Permission | Part of emcc | What it allows, and what you see without it | Groups in the release's demo setup |\n|---|---|---|---|\n";
  for (const r of order) {
    const e = expl[r.id] ?? { title: r.id, allows: "", without: "" };
    const part = r.core ? `ECore${r.parts.length > 1 ? ", and " + r.parts.slice(1).join(", ") : ""}` : r.parts.join(", ");
    const text = `**${cell(e.title)}.** ${cell(e.allows)}${e.without ? " Without it: " + cell(e.without) : ""}`;
    const g = groups.get(r.id);
    t += `| \`${r.id}\` | ${cell(part)} | ${text} | ${g ? "`" + cell(g) + "`" + (g === "*" ? " (everyone who has logged in)" : "") : "none"} |\n`;
  }
  return t;
}

function pluginsTable() {
  let t = "| Plugin | Id | Version | Kind | Category |\n|---|---|---|---|---|\n";
  for (const p of manifests()) t += `| ${cell(p.name)} | \`${cell(p.id)}\` | ${cell(p.version)} | ${cell(p.kind)} | ${cell(p.category)} |\n`;
  return t;
}

function pluginConnections() {
  let t = "| Plugin | Direction | Kinds | What it connects to, and why | Hosts built in |\n|---|---|---|---|---|\n";
  let any = 0;
  for (const p of manifests()) {
    const conns = p.connections ?? [];
    const hosts = p.internet?.hosts ?? [];
    if (!conns.length && !p.internet) continue;
    any++;
    if (!conns.length) {
      t += `| ${cell(p.name)} | – | HTTP | ${cell(p.internet.reason)} | ${hosts.length ? hosts.map((h) => "`" + cell(h) + "`").join(", ") : "none"} |\n`;
      continue;
    }
    conns.forEach((c, i) => {
      t += `| ${i === 0 ? cell(p.name) : ""} | ${cell(c.direction)} | ${cell((c.kinds ?? []).join(", "))} | ${cell(c.reason)} | ${i === 0 ? (hosts.length ? hosts.map((h) => "`" + cell(h) + "`").join(", ") : "none") : ""} |\n`;
    });
    if (p.internet && p.internet.reason && (p.internet.hosts ?? []).length) t += `| | – | HTTP | ${cell(p.internet.reason)} | |\n`;
  }
  return any ? t : "No plugin connects anywhere.\n";
}

// The settings of emcc.properties: every setting of the release's own file, in the file's groups, with its default and the file's
// own comment. A line `# key=value` is a setting that is not set in the release (the value is its default); `key=value` is one the
// release sets. Several settings that share one comment form one row.
function settingsReference(problems) {
  const file = path.join(REPO, "server", "app", "src", "release", "settings", "emcc.properties");
  const lines = fs.readFileSync(file, "utf8").split(/\r?\n/);
  const groups = [];
  let group = null;
  let comment = [];
  let block = null; // settings that share the comment so far
  const flush = () => {
    if (block && group) group.rows.push(block);
    block = null;
  };
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (/^# -{20,}$/.test(line) && /^# [A-Z]/.test(lines[i + 1] ?? "") && /^# -{20,}$/.test(lines[i + 2] ?? "")) {
      flush();
      group = { name: lines[i + 1].slice(2).replace(/\s*\(ADR-\d+\)\s*$/, "").trim(), rows: [] };
      groups.push(group);
      i += 2;
      comment = [];
      continue;
    }
    if (!group) continue;
    const sm = /^(#?)\s?([a-z][a-z0-9-]*(?:\.[a-z0-9-]+)+(?:\[[^\]]+\])?)=(.*)$/.exec(line);
    if (sm && !/^#\s*Example:/.test(line)) {
      if (!block) block = { text: comment.join(" "), settings: [] };
      block.settings.push({ key: sm[2], value: sm[3].trim(), set: sm[1] === "" });
      continue;
    }
    if (line.trim() === "") {
      flush();
      comment = [];
      continue;
    }
    if (line.startsWith("#")) {
      if (block) {
        flush();
        comment = [];
      }
      const t = line.replace(/^#\s?/, "");
      if (!/^-{5,}$/.test(t) && !/^----/.test(t)) comment.push(t.trim());
    }
  }
  flush();
  let t = "";
  for (const g of groups) {
    if (!g.rows.length) continue;
    t += `### ${g.name}\n\n| Setting and its default | What it does |\n|---|---|\n`;
    for (const r of g.rows) {
      const s = r.settings.map((x) => "`" + cell(x.key) + (x.value !== "" ? "=" + cell(x.value) : "=") + "`" + (x.set ? " (set in the release)" : "")).join("; ");
      t += `| ${s} | ${cell(r.text).replace(/<[^<>\s]+>/g, (m) => "`" + m + "`")} |\n`;
    }
    t += "\n";
  }
  if (!groups.length) problems.push("the release's emcc.properties has no groups");
  return t;
}

// Replaces each line %%name%% in a chapter's text by its table.
function expand(text, adminDir, problems, file) {
  return text.replace(/^%%([a-z-]+)%%$/gm, (m, name) => {
    switch (name) {
      case "rights-table":
        return rightsTable(adminDir, problems);
      case "settings-reference":
        return settingsReference(problems);
      case "plugins-table":
        return pluginsTable();
      case "plugin-connections":
        return pluginConnections();
      default:
        problems.push(`${file}: no generated table named ${name}`);
        return m;
    }
  });
}

module.exports = { expand };
