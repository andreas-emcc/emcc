"use strict";
// Builds documents/design/emcc-plugin-concept.pptx: the plugin concept, for plugin developers.
// Same theme and colours as deck.js (APP-6 affiliation colours): accent1 = emcc core,
// accent2 = plugins, accent3 = external systems, accent4 = limits, accent5 = infrastructure.
// Every claim is checked against the SDKs as they are on main (SDK and data model 1.11.0);
// the speaker notes give each slide's sources.

const pptxgen = require("pptxgenjs");
const { THEME, applyTheme } = require("./deck");

const CODE_FONT = "Consolas";

async function buildPluginDeck({ commit, date, output }) {
  const pres = new pptxgen();
  pres.layout = "LAYOUT_WIDE"; // 13.333 x 7.5 in
  pres.theme = { headFontFace: THEME.headFontFace, bodyFontFace: THEME.bodyFontFace };
  pres.title = "emcc – the plugin concept";
  pres.subject = "How plugins are built, for plugin developers";
  pres.author = "emcc project";
  const C = pres.SchemeColor;
  const S = pres.shapes;

  // ---------- Layouts (as in deck.js) ----------
  pres.defineSlideMaster({
    title: "EMCC_TITLE",
    background: { color: "FFFFFF" },
    objects: [
      { placeholder: { options: { name: "title", type: "title", x: 0.8, y: 1.6, w: 7.6, h: 1.8, fontSize: 54, bold: true, color: C.text1, align: "left", valign: "bottom", margin: 0 }, text: "" } },
      { placeholder: { options: { name: "subtitle", type: "body", x: 0.8, y: 3.5, w: 7.6, h: 1.1, fontSize: 24, color: C.text2, align: "left", valign: "top", margin: 0 }, text: "" } },
      { placeholder: { options: { name: "meta", type: "body", x: 0.8, y: 6.0, w: 7.6, h: 0.5, fontSize: 13, color: C.accent6, align: "left", valign: "top", margin: 0 }, text: "" } },
    ],
  });
  pres.defineSlideMaster({
    title: "EMCC_CONTENT",
    background: { color: "FFFFFF" },
    margin: [0.4, 0.6, 0.6, 0.6],
    objects: [
      { placeholder: { options: { name: "title", type: "title", x: 0.6, y: 0.4, w: 12.1, h: 0.8, fontSize: 30, bold: true, color: C.text1, align: "left", valign: "middle", margin: 0 }, text: "" } },
      { text: { text: `emcc · plugin concept · SDK 1.11.0 · Draft · commit ${commit}`, options: { x: 0.6, y: 6.95, w: 8, h: 0.3, fontSize: 10, color: C.accent6, margin: 0 } } },
    ],
    slideNumber: { x: 12.1, y: 6.95, w: 0.6, h: 0.3, fontSize: 10, color: THEME.colors.accent6, align: "right" },
  });

  // ---------- Helpers ----------
  const tint = (color, transparency) => ({ color, transparency });
  const core = (o) => ({ fill: tint(C.accent1, 88), line: { color: C.accent1, width: 1 }, ...o });
  const plugin = (o) => ({ fill: tint(C.accent2, 85), line: { color: C.accent2, width: 1 }, ...o });
  const otherPlugin = (o) => ({ fill: tint(C.accent2, 93), line: { color: C.accent2, width: 0.75, dashType: "sysDash" }, ...o });
  const external = (o) => ({ fill: tint(C.accent3, 85), line: { color: C.accent3, width: 1 }, ...o });
  const contract = (o) => ({ fill: { color: C.background1 }, line: { color: C.accent1, width: 1, dashType: "dash" }, ...o });
  const limit = (o) => ({ fill: tint(C.accent4, 90), line: { color: C.accent4, width: 1 }, ...o });

  function box(slide, runs, o) {
    slide.addText(runs, {
      shape: o.shape || S.ROUNDED_RECTANGLE, rectRadius: o.radius ?? 0.08,
      x: o.x, y: o.y, w: o.w, h: o.h,
      fill: o.fill || { color: C.background1 },
      line: o.line || { color: C.accent1, width: 1 },
      fontSize: o.fontSize || 12, color: o.color || C.text1,
      align: o.align || "center", valign: o.valign || "middle",
      margin: o.margin ?? 0.06, isTextBox: true, objectName: o.name,
    });
  }
  const title2 = (head, sub, headSize = 13, subSize = 10.5) => [
    { text: head, options: { bold: true, fontSize: headSize, breakLine: true } },
    { text: sub, options: { fontSize: subSize, color: C.text2 } },
  ];
  function line(slide, x, y, w, h, o = {}) {
    slide.addShape(S.LINE, {
      x, y, w, h, flipV: !!o.flipV, flipH: !!o.flipH,
      line: { color: o.color || C.text2, width: o.width || 1.25, dashType: o.dash || "solid",
        endArrowType: o.end || undefined, beginArrowType: o.begin || undefined },
      objectName: o.name,
    });
  }
  // A card: a bold heading and sentences, left-aligned.
  function card(slide, head, text, o) {
    box(slide, title2(head, text, o.headSize || 14, o.fontSize || 12), { ...o, align: "left", valign: "top", margin: o.margin ?? 9 });
  }
  // An arrow from one point to another.
  function arrow(slide, x1, y1, x2, y2, name) {
    line(slide, Math.min(x1, x2), Math.min(y1, y2), Math.abs(x2 - x1), Math.abs(y2 - y1),
      { end: "triangle", flipV: y2 < y1, flipH: x2 < x1, name });
  }
  // Points with a bold lead-in: [[head, text], ...] or plain strings.
  function points(slide, items, o) {
    const runs = [];
    items.forEach((it, i) => {
      const last = i === items.length - 1;
      const bullet = { bullet: { indent: 14 }, paraSpaceAfter: o.gap ?? 5 };
      if (Array.isArray(it)) {
        runs.push({ text: it[0] + " ", options: { ...bullet, bold: true, color: C.text1 } });
        runs.push({ text: it[1], options: { color: C.text2, breakLine: !last } });
      } else {
        runs.push({ text: it, options: { ...bullet, color: C.text2, breakLine: !last } });
      }
    });
    slide.addText(runs, { x: o.x, y: o.y, w: o.w, h: o.h, fontSize: o.fontSize || 13, valign: "top", margin: 0, isTextBox: true, objectName: o.name });
  }
  function heading(slide, text, x, y, w, color) {
    slide.addText(text, { x, y, w, h: 0.35, fontSize: 15, bold: true, color: color || C.accent1, margin: 0, isTextBox: true });
  }
  function badge(slide, n, x, y, name) {
    box(slide, String(n), { shape: S.OVAL, x, y, w: 0.32, h: 0.32, fill: { color: C.accent1 }, line: { color: C.accent1, width: 0.5 }, fontSize: 11, color: C.background1, margin: 0, name: name || `Flow badge ${n}` });
  }

  // ---------- 1. Title ----------
  let slide = pres.addSlide({ masterName: "EMCC_TITLE" });
  slide.addText("Plugins in emcc", { placeholder: "title" });
  slide.addText("The plugin concept, for plugin developers", { placeholder: "subtitle" });
  slide.addText(`SDK and data model 1.11.0 · Draft · commit ${commit} · ${date}`, { placeholder: "meta" });
  // A plugin: a manifest, a web part and a server part, each on its own SDK.
  box(slide, "plugin.json", { x: 9.0, y: 1.6, w: 3.4, h: 0.6, ...plugin(), fontSize: 15, name: "Title manifest" });
  box(slide, title2("Web part", "TypeScript · @emc2/plugin-sdk", 15, 11), { x: 9.0, y: 2.4, w: 1.6, h: 1.2, ...plugin(), name: "Title web part" });
  box(slide, title2("Server part", "Java · emc2-plugin-sdk", 15, 11), { x: 10.8, y: 2.4, w: 1.6, h: 1.2, ...plugin(), name: "Title server part" });
  box(slide, "Web SDK", { x: 9.0, y: 3.8, w: 1.6, h: 0.5, ...contract(), fontSize: 12, name: "Title web SDK" });
  box(slide, "Java SDK", { x: 10.8, y: 3.8, w: 1.6, h: 0.5, ...contract(), fontSize: 12, name: "Title Java SDK" });
  box(slide, title2("Shell · ECore", "the browser · the server", 15, 11), { x: 9.0, y: 4.5, w: 3.4, h: 0.9, ...core(), name: "Title core" });
  slide.addNotes(
    "This deck explains how a plugin for emcc is built, for a developer who is about to write one. " +
    "It describes the SDK as it is on main: the Java plugin SDK and the web plugin SDK at 1.11.0, with data model 1.11.0. " +
    "Every claim was checked against the SDKs' code, not only against the documentation. Each slide's notes name the sources, in the repository. " +
    "The full reference is docs/plugins/reference/, one page per concept, and the template to start from is plugins/_template/. " +
    "The product is called emcc; internal names such as the emc2.* keys and the @emc2 packages stay as they are in the code.");

  // ---------- 2. A plugin at a glance: basemap-osm ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("A plugin at a glance: basemap-osm", { placeholder: "title" });
  slide.addText("A real plugin on main: the OpenStreetMap background. It has both parts, and every plugin has this shape.", { x: 0.6, y: 1.3, w: 12.13, h: 0.35, fontSize: 13, italic: true, color: C.accent6, margin: 0, isTextBox: true, objectName: "Glance intro" });
  [
    ["plugin.json: what it declares", "Its id, basemap-osm, and its kind, a background map. That it provides the web service emc2.background-map, which the map view uses. That its server part goes online, to tile.openstreetmap.org, with a reason an administrator can read. Its settings, as a JSON Schema: the tile URL, the highest zoom, the tiles kept in memory and the request timeout. The shell draws their form."],
    ["Server part: a tile proxy in Java", "ECore calls init: it starts one worker, tiles, subscribes it to settings changes, and registers the endpoint GET /tiles/{z}/{x}/{y}.png. start adds a timer that ticks every 500 ms. The worker answers from its cache. On a miss it asks ECore to fetch the tile and returns at once; the tile arrives later as a message. At most 8 fetches run at once."],
    ["Web part: a background for the map", "The shell calls activate. It provides the background-map service: an xyz tile source whose URL is the plugin's own endpoint, with the credit OpenStreetMap asks for. The map view, another plugin, finds it through the service and draws it. A settings change applies without a reload, and the browser never contacts another host."],
  ].forEach(([head, text], i) => card(slide, head, text, { x: 0.6 + i * 4.11, y: 1.8, w: 3.91, h: 2.75, ...plugin(), fontSize: 12.5, name: `Glance ${i + 1}` }));
  // The way of one tile, from the map view to OpenStreetMap and back.
  [
    ["Map view", "another plugin's web part needs a tile", otherPlugin()],
    ["Browser", "GET /api/plugins/basemap-osm/tiles/{z}/{x}/{y}.png", core()],
    ["emcc server", "checks the login, hands the request to the worker", core()],
    ["tiles worker", "answers from its cache, or asks for the tile", plugin()],
    ["OpenStreetMap", "fetched by ECore's outbound HTTP", external()],
  ].forEach(([head, text, style], i, all) => {
    const x = 0.6 + i * 2.5;
    box(slide, title2(head, text, 12, 10), { x, y: 4.8, w: 2.13, h: 0.85, ...style, name: `Tile way ${i + 1}` });
    if (i < all.length - 1) line(slide, x + 2.15, 5.22, 0.33, 0, { begin: "triangle", end: "triangle", name: `Tile way arrow ${i + 1}` });
  });
  slide.addText("Every plugin is a manifest and a server part, a web part or both, each depending only on its own SDK. init and start return within 5 s, activate within 10 s, and plugins load only when the server starts. All 21 plugins on main, the map view included, are built this way; a new one starts from plugins/_template.",
    { x: 0.6, y: 5.85, w: 12.13, h: 0.85, fontSize: 12, color: C.text2, valign: "top", margin: 0, isTextBox: true, objectName: "Glance rule" });
  slide.addNotes(
    "basemap-osm shows OpenStreetMap as a background map. It is small and has both parts, so it shows the whole shape of a plugin. " +
    "Its manifest declares the id; the kind background-map; that it provides the web service emc2.background-map; internet, with the host tile.openstreetmap.org and a reason; the server part's entry class, dev.emcc.plugins.basemaposm.BasemapOsmPlugin; the web part's entry, index.js; and its settings as a JSON Schema with groups and hints, which ECore validates and the shell draws as a form. " +
    "The server part's entry class implements dev.emcc.sdk.Plugin. In init it reads the settings, spawns the worker tiles (TileProxy) with a mailbox of 1 000 that drops the newest when full and is restarted after a failure, subscribes it to settings changes, and registers GET /tiles/{z}/{x}/{y}.png with a fixed timeout. start adds a timer every 500 ms, which the worker uses for its queue and a circuit breaker; stop cancels the timer and the subscription, and ECore stops the workers. " +
    "The worker never waits: a cache miss starts an outbound HTTP request, which ECore runs outside the worker, and the result arrives as the message Fetched; only then are the waiting browser requests answered. At most 8 fetches run at once, below the SDK's 16, to keep to OpenStreetMap's usage policy. " +
    "The web part's activate provides a background-map provider: an xyz source whose URL is ctx.serverBase plus tiles/{z}/{x}/{y}.png, and the attribution. map-view-2d reads every provider of emc2.background-map. The browser may talk only to the emcc server (the Content-Security-Policy), so the proxy is how OpenStreetMap tiles reach it (ADR-0014, ADR-0030). " +
    "In general: ECore calls init, start and stop once each, from one thread, and disables a plugin whose init or start takes more than 5 seconds; the shell calls activate once, with a 10 second timeout. Each part depends only on its SDK (ADR-0002, ADR-0003): the Java artifact dev.emcc:emc2-plugin-sdk and the npm package @emc2/plugin-sdk. ECore reads the plugins only at start and never loads or unloads one while it runs (build-and-install.md). " +
    "Sources: plugins/basemap-osm/plugin.json; server/.../BasemapOsmPlugin.java, TileProxy.java (MAX_CONCURRENT_FETCHES = 8, TICK = 500 ms), TileMsg.java; web/src/index.tsx and provider.ts; plugins/map-view-2d/web/src/activate.tsx (getAll(BACKGROUND_MAP)); server/plugin-sdk/api/.../Plugin.java; docs/plugins/reference/manifest.md.");

  // ---------- 3. The schematic ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Where a plugin sits, and how things flow", { placeholder: "title" });
  const group = (x, y, w, h, label, name) => {
    slide.addShape(S.ROUNDED_RECTANGLE, { x, y, w, h, rectRadius: 0.1, fill: { color: C.background1 }, line: { color: C.accent5, width: 1, dashType: "dash" }, objectName: name });
    slide.addText(label, { x: x + 0.15, y: y + 0.06, w: w - 0.3, h: 0.3, fontSize: 13, bold: true, color: C.accent6, margin: 0, isTextBox: true });
  };
  // Browser
  group(0.6, 1.4, 3.2, 4.15, "Browser", "Browser group");
  box(slide, title2("Shell", "panes · menus · Settings · login session"), { x: 0.75, y: 1.8, w: 2.9, h: 0.65, ...core(), name: "Shell" });
  box(slide, "Web plugin SDK", { x: 0.75, y: 2.55, w: 2.9, h: 0.4, ...contract(), fontSize: 11, name: "Web SDK" });
  box(slide, title2("Your web part", "panels · tools · overlays · fetch"), { x: 0.75, y: 3.05, w: 2.9, h: 0.75, ...plugin(), name: "Your web part" });
  box(slide, title2("Other web parts", "map view · symbols · coordinates"), { x: 0.75, y: 4.35, w: 2.9, h: 0.75, ...otherPlugin(), name: "Other web parts" });
  line(slide, 2.2, 3.82, 0, 0.5, { begin: "triangle", end: "triangle", name: "Services link" });
  slide.addText("services", { x: 2.3, y: 3.9, w: 1.2, h: 0.3, fontSize: 10, italic: true, color: C.text2, margin: 0, isTextBox: true });
  // Browser <-> server
  line(slide, 3.82, 2.12, 0.56, 0, { begin: "triangle", end: "triangle", name: "WebSocket link" });
  badge(slide, 1, 3.94, 1.72);
  line(slide, 3.82, 3.42, 0.56, 0, { begin: "triangle", end: "triangle", name: "HTTPS link" });
  badge(slide, 2, 3.94, 3.02);
  // Server
  group(4.4, 1.4, 4.75, 4.15, "emcc server", "Server group");
  box(slide, "Spring Boot edge · HTTPS · WebSocket · login", { x: 4.55, y: 1.8, w: 4.45, h: 0.45, ...core(), fontSize: 11, name: "Edge" });
  slide.addShape(S.ROUNDED_RECTANGLE, { x: 4.55, y: 2.35, w: 4.45, h: 1.6, rectRadius: 0.08, fill: tint(C.accent1, 88), line: { color: C.accent1, width: 1 }, objectName: "ECore" });
  slide.addText("ECore", { x: 4.65, y: 2.38, w: 4.25, h: 0.28, fontSize: 12, bold: true, color: C.text1, align: "center", margin: 0, isTextBox: true });
  [["Persistence", "Connection and compute tasks", "Streams · conversion"], ["Object store", "Workers · timers · topics", "Output channels"]]
    .forEach((row, r) => row.forEach((label, c) =>
      box(slide, label, { x: 4.65 + c * 1.45, y: 2.72 + r * 0.6, w: 1.37, h: 0.5, fill: { color: C.background1 }, line: { color: C.accent1, width: 0.75 }, fontSize: 10, name: `ECore ${label}` })));
  box(slide, "Java plugin SDK", { x: 4.55, y: 4.05, w: 4.45, h: 0.38, ...contract(), fontSize: 11, align: "left", margin: 0.1, name: "Java SDK" });
  box(slide, title2("Your server part", "workers · endpoints · tasks"), { x: 4.55, y: 4.55, w: 2.15, h: 0.8, ...plugin(), name: "Your server part" });
  box(slide, title2("Other server parts", "cot · simulator · fmv …"), { x: 6.85, y: 4.55, w: 2.15, h: 0.8, ...otherPlugin(), name: "Other server parts" });
  // Flows 3 to 5: from the server parts up through the SDK into ECore.
  [[3, 5.6], [4, 6.5], [5, 8.2]].forEach(([n, x]) => {
    line(slide, x, 3.83, 0, 0.71, { begin: "triangle", end: "triangle", name: `Flow line ${n}` });
    badge(slide, n, x + 0.08, 4.08);
  });
  // Server <-> outside
  line(slide, 9.17, 3.0, 0.56, 0, { begin: "triangle", end: "triangle", name: "Outside link" });
  badge(slide, 6, 9.29, 2.6);
  group(9.75, 1.4, 2.98, 4.15, "Outside systems", "Outside group");
  [["TAK · NVG · AIS · ADS-B", "sockets"], ["WMS and other HTTP services", "outbound HTTP"], ["Radars · UAV video", "UDP, multicast"], ["Systems that call emcc", "service endpoints"]]
    .forEach(([head, sub], i) => box(slide, title2(head, sub, 12, 10), { x: 9.9, y: 1.8 + i * 0.9, w: 2.68, h: 0.78, ...external(), name: `Outside ${head}` }));
  const flows = [
    "WebSocket: a web part's change requests go up, checked against the user; the live picture comes down to every browser.",
    "HTTPS: a web part calls its own endpoints with fetch under ctx.serverBase, and plays its own streams.",
    "Object store: a server part submits change requests, queries and subscribes; every answer arrives as a message.",
    "Messages: workers send and ask (with a timeout), publish and subscribe to topics, and get timer ticks.",
    "Output channels: another plugin's worker sends an item; ECore hands it to the worker that offered the channel.",
    "Outside: sockets only in connection tasks, HTTP through ECore; other systems call service endpoints.",
  ];
  flows.forEach((text, i) => {
    const x = 0.6 + (i % 3) * 4.08, y = 5.72 + Math.floor(i / 3) * 0.6;
    badge(slide, i + 1, x, y + 0.04, `Flow legend badge ${i + 1}`);
    slide.addText(text, { x: x + 0.42, y, w: 3.6, h: 0.55, fontSize: 10, color: C.text2, valign: "top", margin: 0, isTextBox: true, objectName: `Flow ${i + 1}` });
  });
  slide.addNotes(
    "The browser runs the shell; each plugin's web part is loaded into it and uses only the web plugin SDK. Web parts work together through services: typed keys such as the map view, the symbols and the coordinates, which one plugin provides and others use. " +
    "The browser talks only to the emcc server. Flow 1: one WebSocket per session carries the live picture down and a web part's change requests up; the server sets the user from the login session and checks the permission and the layer lock (overview 4.5). " +
    "Flow 2: a web part calls its own plugin's endpoints under /api/plugins/<id>/ with fetch, and plays its own streams there. " +
    "On the server, a thin Spring Boot edge handles HTTP, WebSocket and login; everything behind it, ECore, is plain Java. A plugin's server part sees ECore only through the Java plugin SDK. " +
    "Flow 3: it changes objects only through change requests to the object store, the single writer, and reads them with queries and subscriptions (ADR-0005). " +
    "Flow 4: all its work runs in workers that exchange immutable messages; topics fan messages out, timers send them (ADR-0004). " +
    "Flow 5: an output plugin offers a channel per output link, and any plugin's server part may send to it, as the simulator does (ADR-0037). " +
    "Flow 6: sockets are opened only in connection tasks (ADR-0036), outbound HTTP is made by ECore, and other systems call a plugin's service endpoints. Hosts come only from settings (ADR-0030). " +
    "Sources: docs/architecture/overview.md 4.1 to 4.5; docs/plugins/reference/workers.md, objects.md, channels.md, connections.md, services-and-dependencies.md; PluginContext.java.");

  // ---------- 4. Workers, tasks and timers ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Worker threads: workers, tasks and timers", { placeholder: "title" });
  const runners = [
    ["Worker", "A mailbox and a handler. ECore runs one message at a time, so the handler's fields need no lock. 5 s per call; a watchdog marks one that hangs."],
    ["Timer", "once(delay) or every(period) sends a message to a worker; it never runs plugin code. At least 10 ms; at most 1 000 active per plugin."],
    ["Compute worker · task", "CPU-heavy work on ECore's capped platform threads: a job that ends (a compute worker), or a loop (a compute task, declared in the manifest)."],
    ["Connection task", "The only plugin code that may block, on its own thread: it opens the sockets, with restart and back-off. At most 100 per plugin."],
  ];
  runners.forEach(([head, text], i) => {
    const x = 0.6 + (i % 2) * 3.55, y = 1.45 + Math.floor(i / 2) * 1.92;
    box(slide, title2(head, text, 15, 12), { x, y, w: 3.35, h: 1.75, ...core(), align: "left", valign: "top", margin: 9, name: `Runner ${head}` });
  });
  card(slide, "Ask and reply", "A worker that needs an answer asks another: it sends a request with a timeout, from 1 ms to 10 minutes, and its handler returns at once. Exactly one answer arrives later in its mailbox, as a message: Ok with the reply, Failed, or TimedOut. Messages are records with immutable fields; a worker usually lists the messages it takes in one sealed interface.",
    { x: 7.95, y: 1.45, w: 4.78, h: 2.45, ...core(), headSize: 15, fontSize: 12.5, name: "Ask card" });
  card(slide, "Send and the mailbox", "send never blocks: it returns ACCEPTED, DROPPED or CLOSED. A full mailbox follows its policy: drop the newest, drop the oldest, or keep the latest per key.",
    { x: 7.95, y: 4.05, w: 4.78, h: 1.2, ...core(), headSize: 15, name: "Send card" });
  slide.addShape(S.ROUNDED_RECTANGLE, { x: 0.6, y: 5.4, w: 12.13, h: 1.35, rectRadius: 0.08, fill: tint(C.accent4, 92), line: { color: C.accent4, width: 1 }, objectName: "Rules band" });
  slide.addText("The concurrency rules (C1 to C8), checked by the test kit's PluginRules where it can", { x: 0.8, y: 5.47, w: 11.7, h: 0.32, fontSize: 12.5, bold: true, color: C.accent4, margin: 0, isTextBox: true });
  ["No threads, executors or pools of your own", "No locks, no synchronized", "Messages are immutable records, no arrays", "Every request has a timeout", "Never block in a handler: no sleep, no I/O", "No parallel streams; no preview features"]
    .forEach((text, i) => slide.addText(text, { x: 0.8 + (i % 3) * 3.98, y: 5.86 + Math.floor(i / 3) * 0.4, w: 3.9, h: 0.36, fontSize: 11.5, color: C.text1, margin: 0, isTextBox: true, bullet: { indent: 12 }, objectName: `Rule ${i + 1}` }));
  slide.addNotes(
    "A server part does all its work in workers. A worker is a mailbox and a handler; ECore runs one message at a time, so the handler's fields are private state and need no lock. A handler call has a budget, 5 seconds by default; over it, the watchdog marks the worker HUNG, and a restartable worker gets a fresh handler. " +
    "Messages are records with immutable fields, never arrays. send never blocks and returns ACCEPTED, DROPPED or CLOSED. A full mailbox follows its policy: drop the newest (the default), drop the oldest, or coalesce by key. " +
    "ask sends a request with a fresh ReplyTo and a timeout of 1 ms to 10 minutes; exactly one reply arrives later as a message: Ok, Failed or TimedOut. " +
    "Timers send messages; they never run plugin code. The shortest delay is 10 ms (Timers.MIN_PERIOD), and a plugin has at most 1 000 active timers by default. " +
    "CPU-heavy work goes to a compute worker, on ECore's bounded pool of platform threads, when it is a job that ends, or to a compute task, a loop on a compute thread the manifest declares (1 to 64), when it holds a core for long (ADR-0064). " +
    "A connection task is the only plugin code that may block. It runs on a platform thread of its own and is the only place a plugin opens sockets; ECore restarts it with back-off. At most 100 per plugin (ADR-0036). " +
    "The rules C1 to C8 come from ADR-0004 and ADR-0064; PluginRules in the test kit checks what can be checked statically. " +
    "Sources: docs/plugins/reference/workers.md and connections.md; worker/WorkerSpec.java, Overflow.java, WorkerContext.java; timer/Timers.java; connection/Connections.java (MAX_TASKS = 100); compute/Computes.java (MAX_DECLARED = 64).");

  // ---------- 5. Topics ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Topics: one message, many receivers", { placeholder: "title" });
  box(slide, title2("decoder worker", "publishes each plot it decodes", 13, 10.5), { x: 0.6, y: 1.95, w: 2.4, h: 0.85, ...plugin(), name: "Topic publisher" });
  arrow(slide, 3.02, 2.37, 3.58, 2.37, "Publish arrow");
  box(slide, title2("Topic acme-radar.plot", "a name, and the payload type Plot", 13, 10.5), { x: 3.6, y: 1.95, w: 3.0, h: 0.85, ...core(), name: "Topic box" });
  ["store writer", "statistics", "track filter"].forEach((head, i) => {
    const y = 1.45 + i * 0.65;
    arrow(slide, 6.62, 2.37, 7.23, y + 0.275, `Delivery arrow ${i + 1}`);
    box(slide, title2(head, "its own mailbox and mapper", 12, 10), { x: 7.25, y, w: 2.5, h: 0.55, ...plugin(), name: `Topic subscriber ${i + 1}` });
  });
  slide.addText("An invented example: no plugin on main uses a topic yet. All four workers belong to one plugin, acme-radar.", { x: 10.05, y: 1.5, w: 2.68, h: 1.7, fontSize: 11.5, italic: true, color: C.accent6, valign: "middle", margin: 0, isTextBox: true, objectName: "Topic example note" });
  [
    ["What happens", "A worker publishes one message. ECore puts it in the mailbox of every worker that subscribed, each turned into one of that worker's own messages by its mapper, which runs inside that worker. The publisher does not know who listens, and never waits. A subscriber can join or cancel while the publisher runs."],
    ["When to use one", "When one event interests several workers, and the sender should not know them. For one known receiver, send; for an answer, ask; to follow objects, subscribe to the store; to send data out of emcc, use an output channel (next slide)."],
    ["The rules", "A plugin publishes only to topics that start with its own id, and may subscribe to any plugin's. publish never blocks: each subscriber's mailbox applies its own policy, so a slow subscriber may lose messages, never the publisher. Messages from one publisher arrive in order."],
  ].forEach(([head, text], i) => card(slide, head, text, { x: 0.6 + i * 4.11, y: 3.55, w: 3.91, h: 2.0, ...core(), name: `Topic card ${i + 1}` }));
  card(slide, "Between plugins, and on the web", "Each plugin's classes are its own, so ECore delivers a message only to subscriptions made with the publisher's payload class, and logs a warning for the rest. Between two plugins only a payload type from the SDK gets through, so in practice a topic links the workers of one plugin. Topics exist only in server parts; the web SDK has none, and ECore's own topics are not for plugins.",
    { x: 0.6, y: 5.7, w: 12.13, h: 1.05, ...limit(), headSize: 13, fontSize: 11.5, margin: 7, name: "Topic cautions" });
  slide.addNotes(
    "Topics are typed publish and subscribe between workers, in the server. A Topic is a record of a name and a payload type; the name is dot-separated lowercase words with hyphens, at least two parts, at most 128 characters. " +
    "publish hands the message to every subscriber. subscribe names the target worker and a mapper: plugin code, pure and non-blocking, run inside the target worker, which turns the payload into one of the target's own messages. subscribe returns a Cancellable. " +
    "A plugin may publish only to topics that start with its own id; any other throws IllegalArgumentException. It may subscribe to any plugin's topic. publish never blocks; each subscriber's mailbox applies its own overflow policy, and with coalesceByKey the key comes from the payload. Messages from one publisher reach a subscriber in the order published. " +
    "Use a topic when one event interests several workers that the sender should not know. Use send for one known receiver, ask when an answer is needed, a store subscription to follow objects, and an output channel to send data out of emcc. " +
    "Each plugin has its own class loader, which shares only the Java platform and the SDK with ECore. ECore delivers a publish only to subscriptions made with the publisher's payload class, and warns once for each other subscription (TopicBus; gap G19, changed in M9). So a payload class of one plugin never reaches another plugin's subscriber: between plugins, the payload must be a class from the SDK, and the SDK's classes that are messages are made for other uses, such as ChannelItem and DeclaredItem. In practice a topic links the workers of one plugin. " +
    "The web SDK has no topics, and ECore's internal topics are not for plugins; to follow objects, subscribe to the store. No plugin on main publishes or subscribes to a topic today. The acme-radar example is invented; the SDK's own documentation uses basemap-osm.tile-fetched as an example name. " +
    "Sources: server/plugin-sdk/api/.../topic/Topic.java and Topics.java; server/ecore/.../runtime/TopicBus.java; server/ecore/.../plugin/PluginClassLoader.java; docs/plugins/reference/workers.md (Topics); docs/architecture/plugin-gap-analysis.md G19.");

  // ---------- 6. Output channels ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Output channels: sending data out through another plugin", { placeholder: "title" });
  [["simulator", "its tracks, to the outputs the user picks"], ["uav-simulation", "camera poses, a kind fmv declares"]]
    .forEach(([head, text], i) => {
      box(slide, title2(head, text, 13, 10.5), { x: 0.6, y: 1.45 + i * 1.0, w: 2.6, h: 0.8, ...plugin(), name: `Channel sender ${i + 1}` });
      arrow(slide, 3.22, 1.85 + i * 1.0, 3.73, 2.35, `Send arrow ${i + 1}`);
    });
  box(slide, title2("ECore", "keeps the latest item per object, and hands at most 16 at a time to the offering worker", 13, 10.5), { x: 3.75, y: 1.45, w: 2.9, h: 1.8, ...core(), name: "Channel ECore" });
  [["cot", "offers a channel per TAK link"], ["fmv", "offers a channel per video output"]]
    .forEach(([head, text], i) => {
      arrow(slide, 6.67, 2.35, 7.18, 1.85 + i * 1.0, `Hand arrow ${i + 1}`);
      box(slide, title2(head, text, 13, 10.5), { x: 7.2, y: 1.45 + i * 1.0, w: 2.6, h: 0.8, ...plugin(), name: `Channel offerer ${i + 1}` });
      arrow(slide, 9.82, 1.85 + i * 1.0, 10.33, 2.35, `Out arrow ${i + 1}`);
    });
  box(slide, title2("Outside systems", "over each link: a TAK Server, video receivers", 13, 10.5), { x: 10.35, y: 1.45, w: 2.38, h: 1.8, ...external(), name: "Channel outside" });
  [
    ["What a channel is", "An output plugin offers one channel for each of its output links: cot for each link to a TAK Server, and nvg, gmti and fmv for theirs. Any plugin's server part may send to a channel, and needs no layer to do it."],
    ["How it works", "A sender watches the list of channels and gets it again whenever it changes. It sends an item, and send never blocks. ECore keeps the latest item per object and hands items to the offering plugin's worker. The offering plugin sets the channel's state for its senders: READY, DEGRADED or NOT_SENDING."],
    ["Items and limits", "An item is an object's update or removal, a sensor report, or a kind a plugin declares, with a JSON payload of at most 64 KiB. Each link has a highest classification, and the offering plugin skips what lies above it. Input channels are reserved, not built yet."],
  ].forEach(([head, text], i) => card(slide, head, text, { x: 0.6 + i * 4.11, y: 3.55, w: 3.91, h: 2.0, ...core(), name: `Channel card ${i + 1}` }));
  card(slide, "Topic or channel?", "A topic copies a message to every subscriber, inside the server. A channel has one receiver, the plugin that offers it; it keeps only the latest item per object, and it leads out of emcc.",
    { x: 0.6, y: 5.7, w: 12.13, h: 1.05, fill: { color: C.background2 }, line: { color: C.background2, width: 0.5 }, headSize: 13, fontSize: 12, margin: 7, name: "Topic or channel" });
  slide.addNotes(
    "Output channels carry data out of emcc without a layer (ADR-0037). Every output link of an output plugin is offered as a channel: cot offers one per link to a TAK Server, and nvg, gmti and fmv offer theirs. " +
    "Other plugins' server parts watch the list of channels and send to the ones they choose: the simulator sends its tracks and its sensors' reports to the outputs the user picks, and uav-simulation sends camera poses, the kind fmv.camera-pose that fmv declares, to fmv's video outputs. " +
    "Items are ChannelItem.Update, Removal and SensorReport, or a DeclaredItem of a kind a plugin declares in its manifest's channelKinds, with a JSON payload checked against the kind's schema, at most 64 KiB. ECore keeps the latest item per object for each channel, at most 16 handed over at a time and 10 000 pending; a plugin offers at most 100 channels. send never blocks. " +
    "The offering plugin sets the channel's state for its senders, and skips objects above the link's highest classification. Input channels are specified but reserved: not in the API yet. " +
    "A topic copies each message to every subscriber, inside the server; a channel has one receiver, keeps only the latest item per object, and leads out of emcc. " +
    "Sources: channel/Channels.java (MAX_OFFERED, MAX_IN_FLIGHT, MAX_PENDING), ChannelItem.java, DeclaredItem.java; the offers in plugins/cot OutputEngine.java, nvg LinksWorker.java, gmti LinkWorker.java and fmv out/OutputWorker.java; the senders in simulator SimulatorPlugin.java and Outputs.java, and uav-simulation CameraWorker.java; plugins/fmv/plugin.json (channelKinds); docs/plugins/reference/channels.md; docs/plugins/sdk-v1.md (input channels reserved); ADR-0037.");

  // ---------- 7. Objects and change requests ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Objects: change requests to one writer", { placeholder: "title" });
  box(slide, title2("Change request", "create · update · delete\nan object or a layer", 14, 11), { x: 0.6, y: 1.55, w: 2.3, h: 1.1, ...plugin(), name: "Flow request" });
  line(slide, 2.92, 2.1, 0.5, 0, { end: "triangle", name: "Flow arrow 1" });
  box(slide, title2("Object store", "the single writer: checks, orders and answers once", 14, 11), { x: 3.45, y: 1.55, w: 2.6, h: 1.1, ...core(), name: "Flow store" });
  line(slide, 6.07, 2.1, 0.5, 0, { end: "triangle", name: "Flow arrow 2" });
  box(slide, title2("Change event", "or a rejection, to the requester only", 14, 11), { x: 6.6, y: 1.55, w: 2.3, h: 1.1, ...core(), name: "Flow event" });
  line(slide, 8.92, 2.1, 0.5, 0, { end: "triangle", name: "Flow arrow 3" });
  box(slide, title2("Everyone", "live picture · subscriptions · storage", 14, 11), { x: 9.45, y: 1.55, w: 3.28, h: 1.1, ...core(), name: "Flow everyone" });
  card(slide, "From a server part", "It builds a change, a create, update or delete of an object or a layer, and submits it with a timeout; the handler returns at once. One answer arrives later as a message: Applied with the event, Rejected with a code, or Unknown when the timeout came first. An object from an outside system carries its identity there, such as a track number, and the store refuses a second object with the same one. To read, a worker queries once, or subscribes: a snapshot first, then each change.",
    { x: 0.6, y: 3.0, w: 6.4, h: 2.15, ...plugin(), fontSize: 12.5, name: "Server changes" });
  card(slide, "From a web part", "It submits a change with the SDK's helpers and awaits the outcome. Every request from a web part is a user's: the server checks the user's permission and the layer lock first.",
    { x: 0.6, y: 5.35, w: 6.4, h: 1.25, ...plugin(), fontSize: 12.5, name: "Web changes" });
  points(slide, [
    ["An update replaces the core content as a whole:", "send it complete, built from the latest state; a field left out is removed."],
    ["A server part's own changes carry no user:", "no permission is checked, and they pass a layer's lock."],
    ["Queries and subscriptions filter by", "layer, data type, source, external identity, area, workspace and ids."],
    ["Last write wins:", "baseVersion is recorded, not checked."],
    ["Ids are UUID v7, made by the creator:", "the web SDK has ctx.newId(); a Java plugin makes its own."],
  ], { x: 7.35, y: 3.0, w: 5.38, h: 3.75, fontSize: 13, gap: 9, name: "Object points" });
  slide.addNotes(
    "Every change to an object or a layer is a change request to the object store, the only writer (ADR-0005). It checks the request, orders it, and answers it exactly once: a change event, which goes to the live picture, to every matching subscription and to storage, or a rejection to the requester only. " +
    "In Java, Change builds the request: createObject, updateObject, deleteObject, and the same for layers. withExternalRef gives an object its identity in an outside system, unique per system; bySystem names where the change comes from. store().submit returns at once; the outcome arrives as a message: Applied with the event, Rejected with a code such as VALIDATION_FAILED, PERMISSION_DENIED or LAYER_LOCKED, or Unknown after the timeout, when it may or may not have been applied. " +
    "An update replaces the core content as a whole: type, data type, source, time, layer, geometry, symbol, style, properties, label and relations; a field left out is removed. " +
    "A web part submits with ctx.changes.submit and the changeRequests helpers. Every request from a web part is a user's: the server checks the user's permission and the layer lock first. A server part's own changes carry no user, so they pass the lock and no permission is checked. " +
    "Queries and subscriptions filter by layer, data type, data source, external system or identity, area, workspace and, since 1.10.0, ids. A subscription gives a snapshot, then changes in order. " +
    "There is no optimistic locking: baseVersion is recorded but not checked, and the last write wins. A simulator may send moves with notSaved(), applied and sent but not written to disk (ADR-0041). " +
    "Ids are UUID version 7, made by the creator: the web SDK has ctx.newId(); the Java SDK has no public generator, so a server part makes its own (cot has UuidV7.java). " +
    "Sources: store/Store.java, Change.java, ChangeOutcome.java, ObjectQuery.java; model/ChangeRejection.java; web/plugin-sdk/src/context.ts (changes, changeRequests, newId); docs/plugins/reference/objects.md; model/README.md (rule 12, one answer per request; the update rules; baseVersion not checked).");

  // ---------- 8. Schemas ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("The schemas: the data model and the manifest", { placeholder: "title" });
  heading(slide, "The data model: JSON Schema in model/", 0.6, 1.4, 4.0);
  points(slide, [
    ["map-object, layer", "what the store holds"],
    ["change-request, change-event, change-rejection", "how it changes"],
    ["geometry, security-label, common", "the parts"],
    ["plugin-manifest", "what a plugin declares"],
    ["Written by hand in both SDKs,", "dev.emcc.sdk.model and model.ts, and checked against the schema's examples. Frozen per release; changes only through a CR."],
  ], { x: 0.6, y: 1.85, w: 4.0, h: 3.0, fontSize: 12, gap: 6, name: "Model points" });
  card(slide, "A map object's content", "A type: what it is on the map, such as core.symbol. A data type: what kind of information, such as cot.cot. A data source, a layer, a time, and a geometry in longitude, latitude order. A symbol, with its standard and code, or a style. A security label. And extensions: one JSON object per plugin id, where each plugin keeps its own data, such as cot's callsign.",
    { x: 4.9, y: 1.45, w: 3.95, h: 2.7, ...core(), headSize: 14, fontSize: 12.5, name: "Object content" });
  heading(slide, "What the manifest declares", 9.15, 1.4, 3.6);
  points(slide, [
    ["Data:", "dataTypes, fields, fieldSets, relationKinds, channelKinds, symbolPalettes"],
    ["Access:", "permissions"],
    ["Reach:", "internet, connections, folders, compute"],
    ["UI:", "workspaces; web services in provides, requires, uses"],
    ["Settings:", "a JSON Schema with form hints; ECore validates and the shell draws the form"],
  ], { x: 9.15, y: 1.85, w: 3.58, h: 3.45, fontSize: 12, gap: 6, name: "Manifest points" });
  slide.addShape(S.ROUNDED_RECTANGLE, { x: 0.6, y: 4.85, w: 12.13, h: 1.2, rectRadius: 0.08, fill: { color: C.background2 }, line: { color: C.background2, width: 0.5 }, objectName: "Schema rules" });
  points(slide, [
    ["Longitude, latitude,", "WGS84, everywhere; a security label on every object and layer."],
    ["Four object types the map draws:", "core.symbol, core.multipoint (a tactical graphic), core.shape, core.text. A plugin's data rides in its own extension, not in a type of its own."],
  ], { x: 0.8, y: 4.97, w: 11.8, h: 1.0, fontSize: 12.5, gap: 5, name: "Schema rule points" });
  slide.addNotes(
    "The data model is JSON Schema in model/schemas, owned by the PDA and frozen per release, now 1.11.0. map-object and layer describe what the store holds; change-request, change-event and change-rejection how it changes; geometry, security-label and common the parts; and plugin-manifest what a plugin declares. The Java SDK's dev.emcc.sdk.model types and the web SDK's model.ts are written by hand and checked by contract tests against the schema's valid and invalid examples. " +
    "A map object's content has a type (what it is on the map), a data type (what kind of information, declared by a plugin or core.general), a data source, a layer, a geometry in longitude, latitude order, a symbol or a style, a security label, and extensions: one JSON object per plugin id. " +
    "The schema allows a plugin's own object type, <plugin-id>.<name>, but advises core types plus an extension, so that every plugin can show the object: the map view draws a type it does not know as a neutral fallback marker at its first point (map-view-2d drawData.ts). " +
    "The manifest declares the plugin's data types, fields, field sets, relation kinds, channel kinds and symbol palettes; its permissions; what it reaches (internet hosts, connections, local folders, compute threads); its workspaces and web services; and its settings as a JSON Schema with form hints, which ECore validates and the shell draws as a form. Members it does not know are refused. " +
    "Sources: model/schemas/*.schema.json; model/examples/valid/change-request-update-object-with-fields.json (the symbol and label shapes); model/README.md; docs/plugins/reference/manifest.md (At a glance); ADR-0007.");

  // ---------- 9. Keys and names ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Keys and names: what a plugin may name", { placeholder: "title" });
  const hdr = (t) => ({ text: t, options: { bold: true, color: C.background1, fill: { color: C.accent1 } } });
  const row = (a, b, c) => [{ text: a, options: { bold: true } }, { text: b, options: { fontFace: CODE_FONT } }, { text: c, options: { fontFace: CODE_FONT } }];
  slide.addTable([
    [hdr("What"), hdr("Form"), hdr("Example on main")],
    row("Extension namespace", "extensions.<id>", "extensions.cot"),
    row("Data type, relation kind, workspace", "<id>.<name>", "simulator.route"),
    row("Field set, channel kind", "<id>.<name>", "cot.unit, fmv.camera-pose"),
    [{ text: "Topic, own web service key", options: { bold: true } }, { text: "<id>.<name>", options: { fontFace: CODE_FONT } }, { text: "none on main yet", options: { italic: true, color: C.text2 } }],
    row("Own permission", "plugin.<id>.<name>", "plugin.simulator.run"),
    row("Endpoints", "/api/plugins/<id>/…", "/api/plugins/basemap-osm/tiles"),
    row("Java package", "dev.emcc.plugins.<id, no hyphens>", "dev.emcc.plugins.basemaposm"),
    row("npm package of the web part", "@emc2/plugin-<id>", "@emc2/plugin-basemap-osm"),
  ], { x: 0.6, y: 1.45, w: 7.9, colW: [2.4, 2.55, 2.95], fontSize: 11, color: C.text1, border: { type: "solid", pt: 0.5, color: "D5DAE0" }, fill: { color: C.background1 }, rowH: 0.42, margin: 0.06, valign: "middle", objectName: "Names table" });
  heading(slide, "Keys of objects, layers and settings", 8.85, 1.4, 3.88);
  points(slide, [
    ["Object and layer ids:", "lowercase UUID v7, made by whoever creates them."],
    ["External identity:", "(system, id), kept for life; the store refuses a second object with the same one."],
    ["Settings keys:", "the plugin's own property names, not prefixed: ECore keeps settings per plugin. ECore's own are emc2.*."],
    ["Documents:", "keys [a-z0-9][a-z0-9.-]*, at most 128 characters, in the plugin's own namespace."],
    ["Reserved ids:", "emc2, emcc, core, and emc2-…, emcc-…, core-…"],
  ], { x: 8.85, y: 1.85, w: 3.88, h: 4.4, fontSize: 12, gap: 7, name: "Key points" });
  slide.addText("Shared names come from the SDK: emc2.map-view, emc2.symbols, emc2.coordinates, objects.edit, layers.edit, settings.admin, core.general.", { x: 0.6, y: 5.45, w: 7.9, h: 0.75, fontSize: 12, italic: true, color: C.accent6, valign: "top", margin: 0, isTextBox: true, objectName: "Shared names note" });
  slide.addNotes(
    "Almost every name a plugin declares derives from its id, so plugins never collide. The id is lowercase words joined by hyphens, at most 64 characters, and equals the folder name; an outside plugin's id starts with its vendor's prefix. " +
    "The id is the plugin's extension namespace and the prefix of its data types, relation kinds, workspaces, field sets, channel kinds, topics and own service keys. Its own permissions are plugin.<id>.<name>, its endpoints live under /api/plugins/<id>/, and its Java classes in dev.emcc.plugins plus the id without hyphens. ECore, the store, the shell, the SDK or the test kit check most of these; the table in manifest.md says which. " +
    "Objects and layers are keyed by lowercase UUIDs, version 7, generated by whoever creates them. An object received from an outside system also carries an external identity, a system and an id, which the store keeps for the object's life and refuses twice (EXTERNAL_REF_EXISTS). " +
    "A plugin's settings keys are its own property names and are not prefixed, since ECore keeps the settings per plugin; the server's own settings are emc2.*. Plugin documents and user documents use short keys in the plugin's own namespace. " +
    "Reserved: emc2, emcc and ids starting emc2- or emcc- (the schema refuses them), core and core- (ECore refuses them). " +
    "The table's examples are real names on main: cot's extension and field set unit, simulator's data type and permission, fmv's channel kind, and basemap-osm's endpoint and packages. No plugin on main has a topic or a web service key of its own yet. " +
    "Shared names come from the SDK: the service keys emc2.map-view, emc2.background-map, emc2.symbols, emc2.coordinates and emc2.object-list; the core permissions; and the built-in data type core.general. " +
    "Sources: docs/plugins/reference/manifest.md (id, Naming); the plugin.json files of cot, simulator, fmv and basemap-osm; Permissions.java; model/README.md (ids); objects.md (external identity, documents); services-and-dependencies.md (keys).");

  // ---------- 10. Endpoints and URL calls ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("API and URL calls", { placeholder: "title" });
  const urlRow = (a, b, c) => [{ text: a, options: { fontFace: CODE_FONT, fontSize: 10.5 } }, { text: b }, { text: c }];
  slide.addTable([
    [hdr("URL"), hdr("What"), hdr("Who may call")],
    urlRow("/api/plugins/<id>/…", "Your endpoints, for your web part: GET, or POST with JSON or a raw body", "A logged-in user with the endpoint's permission; a POST names one, or checks the user itself"),
    urlRow("/api/plugins/<id>/stream/<name>", "Your streams: an endless download, e.g. video", "A user with the stream's permission"),
    urlRow("/api/services/<id>/…", "Service endpoints, for other systems", "Anyone who reaches the server: no authentication yet"),
    urlRow("/plugins/<id>/web/…", "Your built web files (ctx.webBase)", "The browser"),
    urlRow("outbound HTTP", "GET or POST to a host your settings name, made by ECore", "Your server part: ≤ 16 calls at once, no redirects"),
  ], { x: 0.6, y: 1.45, w: 7.4, colW: [2.45, 2.75, 2.2], fontSize: 11, color: C.text1, border: { type: "solid", pt: 0.5, color: "D5DAE0" }, fill: { color: C.background1 }, rowH: 0.55, margin: 0.06, valign: "middle", objectName: "URL table" });
  card(slide, "Register, then answer once", "In init a server part registers each endpoint: GET or POST, a path template such as /tiles/{z}/{x}/{y}.png, a permission when it needs one, a timeout, and the worker that answers. A request reaches that worker as a message. The worker answers exactly once, at once or from a later message, as basemap-osm does when its tile arrives. The web part calls its own endpoints with fetch under ctx.serverBase; the shell adds the session.",
    { x: 8.3, y: 1.45, w: 4.43, h: 3.4, ...plugin(), fontSize: 12, name: "Endpoint card" });
  points(slide, [
    ["Request:", "EndpointRequest: path, path parameters, query, headers, user, body or raw body, the user's time, caller, deadline."],
    ["Reply:", "HttpReply.of(status, headers, body), .json(status, value), .status(code)."],
    ["ECore answers first:", "404, 405, 403, 415, 413, 400; 503 when the mailbox is full, 504 after the timeout (100 ms to 60 s)."],
  ], { x: 0.6, y: 5.2, w: 12.13, h: 1.2, fontSize: 12.5, gap: 5, name: "Endpoint points" });
  slide.addNotes(
    "A server part serves HTTP endpoints under /api/plugins/<id>/, registered in init with a path template. A request reaches a worker as a message built from an EndpointRequest, and the worker answers once through its ResponseHandle, now or from a later handler call. " +
    "SDK 1.x has GET and POST only. A POST takes a JSON body, which ECore checks and parses, or from 1.6.0 a raw body of named media types up to 16 MiB. A POST endpoint must name a permission, unless its handler checks the user itself (checksUserItself) or it is a service endpoint. Every endpoint that changes something names the permission it needs, and ECore answers 403 without delivering the request (overview 4.4, ADR-0022). " +
    "ECore answers itself, before the worker sees the request: 404, 405 with Allow, 403, then for a POST 415, 413 and 400; 503 when the worker's mailbox refuses the request, 504 when the worker does not answer within the endpoint's timeout, 100 ms to 60 s, 10 s by default. It never repeats a request. " +
    "Streams are served by ECore under the plugin's /stream/ path, each with the permission a viewer needs and a security label (SDK 1.8.0). Service endpoints, from 1.6.0, are for other systems without a browser session, under /api/services/<id>/, and have no authentication yet; ADR-0055 plans Keycloak client credentials and per-link tokens later. " +
    "The web part calls its own endpoints with fetch under ctx.serverBase; the shell adds the session header, so the endpoint gets that session's chosen time. " +
    "Outbound HTTP is made by ECore for the server part: GET or POST over http or https, no redirects, a 1 MiB request body, responses up to 10 MiB by default or 16 MiB, at most 16 calls at once; credentials by name, so the plugin never sees a token. Hosts come only from settings, never from a request, a message or an object (ADR-0030). " +
    "Sources: http/Endpoint.java, Endpoints.java, EndpointRequest.java, HttpReply.java, ResponseHandle.java; docs/plugins/reference/connections.md, streams.md, permissions-and-labels.md; web/plugin-sdk/src/context.ts (serverBase, webBase); ADR-0055 point 5.");

  // ---------- 11. Other plugins' objects ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Working with other plugins' objects", { placeholder: "title" });
  slide.addShape(S.ROUNDED_RECTANGLE, { x: 0.6, y: 1.45, w: 5.6, h: 4.25, rectRadius: 0.1, fill: { color: C.background2 }, line: { color: C.accent5, width: 0.75 }, objectName: "Object frame" });
  slide.addText("One map object", { x: 0.8, y: 1.52, w: 5.2, h: 0.3, fontSize: 12, bold: true, color: C.accent6, margin: 0, isTextBox: true });
  box(slide, title2("Core content", "type · geometry · symbol · style · label · relations", 13, 10.5), { x: 0.8, y: 1.9, w: 5.2, h: 0.75, ...core(), name: "Core content" });
  box(slide, title2("extensions.<your id>", "yours: write it, from the current object", 13, 10.5), { x: 0.8, y: 2.8, w: 5.2, h: 0.75, ...plugin(), name: "Own namespace" });
  box(slide, title2("extensions.cot · callsign", "declared editableByOthers: name it in the change", 13, 10.5), { x: 0.8, y: 3.7, w: 5.2, h: 0.75, ...otherPlugin(), name: "Editable field" });
  box(slide, title2("extensions.simulator · …", "everything else: forward untouched", 13, 10.5), { x: 0.8, y: 4.6, w: 5.2, h: 0.75, fill: { color: C.background1 }, line: { color: C.accent5, width: 0.75, dashType: "sysDash" }, name: "Other namespace" });
  card(slide, "Setting another plugin's field", "A change names the field: the plugin, the field's name and the new value, or null to remove it. Only a field that its plugin declares editableByOthers may be named, such as cot's callsign.",
    { x: 6.55, y: 1.45, w: 6.18, h: 1.15, ...otherPlugin(), headSize: 14, fontSize: 12.5, name: "Fields card" });
  points(slide, [
    ["The store enforces it:", "on an update it applies only your namespace; others come from the stored object, whatever you sent."],
    ["On a create", "every namespace is kept, so an imported object keeps what it was exported with."],
    ["Declared fields", "are checked against their declaration: type, unit, limits, choices; at most 64 per change."],
    ["Build from the current object:", "others may have set your editable fields since you read it."],
    ["Cooperate without importing:", "the store, editable fields, channels and topics on the server; services on the web; start order by dependsOn."],
  ], { x: 6.55, y: 2.85, w: 6.18, h: 3.8, fontSize: 13.5, gap: 10, name: "Other plugins points" });
  slide.addNotes(
    "Every object carries a core content and extensions, one JSON object per plugin id. A plugin writes only its own namespace, extensions.<its id> (ADR-0007). The store enforces this: on an update it applies only the requesting plugin's namespace, present replaces it, an empty object removes it, absent keeps it, and every other namespace is taken from the stored object; it is ignored, never rejected. On a create every namespace in the request is accepted, so an imported object keeps what it was exported with. " +
    "A plugin declares fields in its manifest, with labels, units and limits, so that editors can show them. A field declared editableByOthers may be set by any plugin, by naming it in the change with withFields, never by writing the other plugin's namespace into the content (ADR-0038, data model 1.2.0). The store checks each value against its declaration and applies it after the content; a change names at most 64 fields. " +
    "Since others may set your editable fields, build your own namespace from the current object on every update. " +
    "Plugins never import each other. On the server they work together through the store, editable fields, output channels and topics; there is no server-side service registry. On the web, through services. ECore and the shell start plugins in dependsOn order. " +
    "There is no query by extension namespace or by field value. " +
    "Sources: model/Extensions.java (with), store/Change.java (withFields), model/FieldValue.java, DeclaredField.java (editableByOthers), model/ChangeRequest.java (MAX_FIELDS = 64); docs/plugins/reference/objects.md and services-and-dependencies.md; CLAUDE.md section 4 (Extensions).");

  // ---------- 12. What a plugin can put on the map ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("What a plugin can put on the map", { placeholder: "title" });
  heading(slide, "It can", 0.6, 1.4, 6.0, C.accent2);
  points(slide, [
    ["Objects, for every user:", "any plugin, server or web part, creates symbols, tactical graphics, shapes (point, line, polygon, circle, ellipse, arc band, corridor) and texts through change requests. The draw plugins are editors on this same API, not a gate."],
    ["Relation lines", "between objects, of kinds it declares."],
    ["An overlay, in one browser:", "points, lines, areas, labels and symbols; up to 20 000 items and 200 000 positions. Never shared, never saved."],
    ["Fade lists, interactions:", "fade objects in this browser; let the user draw, pick or drag, then send the change itself."],
    ["A background map:", "xyz tiles or WMS through its own server part, or vector data."],
    ["A control in a map corner:", "a React component, not tied to positions."],
  ], { x: 0.6, y: 1.9, w: 6.0, h: 4.9, fontSize: 14, gap: 12, name: "Can points" });
  heading(slide, "It cannot", 6.95, 1.4, 5.78, C.accent4);
  points(slide, [
    ["Draw with its own renderer:", "no OpenLayers types and no canvas of its own; only the map view plugin draws the Map Pane."],
    ["Show an image or a raster", "above the background: no image item, and one background at a time."],
    ["Share a drawing that is not an object:", "overlays and fade lists stay in one browser."],
    ["Draw from a server part", "other than through objects."],
    ["Get its own look for its own type:", "an unknown object type is drawn as a neutral marker at its first point."],
    ["Turn a position into a pixel,", "or follow pointer down and up."],
  ], { x: 6.95, y: 1.9, w: 5.78, h: 4.9, fontSize: 14, gap: 12, name: "Cannot points" });
  slide.addNotes(
    "The owner asked whether a plugin can draw on the map directly, without the draw plugins. It can, within limits. " +
    "Anything lasting and shared is an object. Any plugin, from its server part or its web part, may create and change objects through change requests: core.symbol, core.multipoint, core.shape with the geometries Point, LineString, Polygon, Circle, Ellipse, ArcBand and Corridor, and core.text. The map view draws them for every user. draw-symbols, draw-shapes and draw-tactical are editors that use exactly this API, with no privileges of their own. Relation lines between objects come from relation kinds a plugin declares. " +
    "Anything temporary goes in the plugin's own overlay, from MapView.createOverlay(): points, lines with geodesic edges, areas, labels and APP-6 symbols, at most 20 000 items and 200 000 positions; an overlay over the caps draws nothing. It is drawn in one browser only, never shared or saved. A fade list fades objects in this browser. Interactions let the user draw, pick a point, drag or edit; they change nothing, and the plugin sends the change. " +
    "A plugin may provide a background map: xyz tiles or WMS through its own server part, or vector data. And addMapPaneOverlay puts a React component in a corner of the Map Pane, as user interface, not at a map position. " +
    "It cannot draw with its own renderer: the SDK exposes no OpenLayers types, by the owner's decision (no escape hatch), rule R46 forbids reaching OpenLayers directly, and only the map-view plugin gets the Map Pane. There is no image, raster or icon item; a raster comes only as the background, and MapType holds one background at a time. requirements.md asks for bitmap images on the map, which is not met yet. " +
    "An object of a plugin's own type is drawn as a neutral fallback marker at its first point (map-view-2d drawData.ts). The map view gives no position to pixel, and pointer events are click and move only. The gap analysis G6 plans these steps: position to pixel, fit to an area and an image overlay first, then pointer down and up, then a layer a plugin draws through a neutral canvas. " +
    "Sources: web/plugin-sdk/src/services.ts (lines 1 to 3, MapView, OverlayItem, MapType); web/plugin-sdk/src/context.ts (addMapPaneOverlay, setMapView); plugins/map-view-2d/web/src/core/drawData.ts; model/schemas/map-object.schema.json and geometry.schema.json; docs/plugins/reference/map.md and rules.md (R46); requirements.md (graphical objects, bitmap images); docs/architecture/plugin-gap-analysis.md G6.");

  // ---------- 13. Limits and what future plugins would need ----------
  slide = pres.addSlide({ masterName: "EMCC_CONTENT" });
  slide.addText("Limits today, and what future plugins would need", { placeholder: "title" });
  const limits = [
    ["Images on the map", "No image or raster above the background, and no position to pixel (G6). The requirements ask for images."],
    ["Live data to a web part", "A server part cannot push to its web part, which polls an endpoint or reads a stream (G17)."],
    ["Server-side services", "Server parts cannot ask each other; between plugins, a topic works only with the SDK's types (G3)."],
    ["Input channels", "Specified and reserved, not built: no plugin receives items through a channel yet (ADR-0037)."],
    ["Store queries", "No query by extension or field value, no optimistic locking (the last write wins), and no history."],
    ["Access by label", "Labels do not yet restrict who may read an object or watch a stream."],
    ["Changes for a user", "A server part's changes carry no user, so it cannot act on a user's behalf (G12)."],
    ["HTTP", "GET and POST only, both ways; service endpoints have no authentication yet (ADR-0055)."],
    ["Loading", "Plugins load only at start and never unload; a web part gets no teardown signal; plugins are trusted."],
    ["Small gaps", "The Java SDK has no UUID v7 generator, and there is no store for large or binary data (G15)."],
  ];
  limits.forEach(([head, text], i) => {
    const x = 0.6 + (i % 2) * 4.1, y = 1.45 + Math.floor(i / 2) * 0.93;
    box(slide, title2(head, text, 12.5, 10.5), { x, y, w: 3.95, h: 0.82, ...limit(), align: "left", valign: "top", margin: 6, name: `Limit ${head}` });
  });
  heading(slide, "Future ideas, and what they need", 8.95, 1.4, 3.78, C.accent3);
  points(slide, [
    ["3D map view:", "needs vertical extents in the data model, a terrain provider and 3D in MapView. The model library has no web call yet."],
    ["KML:", "required, and listed as later."],
    ["HLA:", "would be an in and out plugin; linking an RTI needs a CR for its licence (spike S11)."],
    ["PostgreSQL and MAVLink (M11):", "the proposed plan needs no SDK change; a code for an unavailable store is the owner's choice."],
    ["Video wall (M12):", "needs an API for pop-out windows."],
  ], { x: 8.95, y: 1.85, w: 3.78, h: 4.85, fontSize: 12, gap: 8, name: "Future points" });
  slide.addText("Each addition comes through a change request and an SDK release. G-numbers: the gap analysis (docs/architecture).", { x: 0.6, y: 6.2, w: 8.05, h: 0.5, fontSize: 11.5, italic: true, color: C.accent6, valign: "top", margin: 0, isTextBox: true, objectName: "Limits note" });
  slide.addNotes(
    "Limits of SDK 1.11.0 that a plugin developer meets, each from a written source; none is invented. " +
    "Images on the map: overlay kinds are closed with no image, there is no position to pixel and pointer events are click and move only (gap analysis G6, Later); requirements.md asks for bitmap images on the map. " +
    "Live data to a web part: the web SDK has no topics and no WebSocket channel to its own server part; it polls its endpoints or reads a one-way stream (G17, Later; sdk-v1.md open points: WebSocket channels when a plugin needs them). " +
    "Server-side services: Workers spawns only the plugin's own workers and there is no service registry on the server (G3); ECore delivers a topic only to subscriptions with the publisher's payload class (TopicBus, G19), so between plugins only SDK types work. " +
    "Input channels are specified and reserved, not in the API (sdk-v1.md; ADR-0037 point 5: built when a first plugin needs them). " +
    "The store: no query by extension namespace (objects.md) or by field value; baseVersion is recorded but not checked, last write wins (objects.md; model/README.md, under rule 12 and the unsaved updates); no history or timeline (ADR-0045; overview: Later). " +
    "Access by label: reading is not yet restricted by label (permissions-and-labels.md; ADR-0022 point 8); a stream's label is not checked against the viewer. " +
    "Changes on behalf of a user from a server part: when a server part needs it (sdk-v1.md; G12). " +
    "HTTP: GET and POST only, inbound and outbound (Endpoint.java; connections.md); service endpoints have no authentication yet (ADR-0055 point 5 and Q1). " +
    "Loading: ECore reads plugins only at start and never loads or unloads one while it runs (build-and-install.md); the web part has no teardown signal (sdk-v1.md: when needed); ECore does not check a plugin's code at load, plugins are trusted (build-and-install.md; G4). " +
    "Small gaps: model/README.md says the SDKs provide a UUID generator, but the Java SDK has no public one (cot writes its own UuidV7); plugin documents are at most 1 MiB each and 1 000 per plugin, and folders are read only, so there is no store for large or binary data (objects.md; G15). " +
    "Future ideas. A 3D map view needs vertical extents in the data model, a terrain provider in the SDK, a live picture change and 3D counterparts of MapView (docs/architecture/3d-view.md section 4); the model library has no web SDK call yet (models.md; ADR-0067 point 9). KML is required (requirements.md) and listed as later in the overview. HLA would be an in and out plugin; linking an RTI needs a change request for its licence (3d-view.md section 5; spike S11). " +
    "For M11, PostgreSQL with PostGIS and MAVLink: the proposed plan, not yet decided by the owner, needs no SDK change; a rejection code for an unavailable store is the owner's question Q16 (docs/architecture/m11-plan.md on branch aca/m11-plan). M12's video wall needs a pop-out window API (docs/status.md, M12). " +
    "No change request asking for a plugin API addition is open today: every CR in the index is approved, rejected or decided. " +
    "Main source for the gaps: docs/architecture/plugin-gap-analysis.md (written against SDK 1.8.0; the items fixed since, such as declared channel kinds, own service keys, channel state and queries by id, are left out).");

  await pres.writeFile({ fileName: output });
  await applyTheme(output, THEME);
}

module.exports = { buildPluginDeck };
