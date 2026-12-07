// Builds "Så byggdes emcc", the owner's talk on how emcc was made (Swedish, 16:9), into
// dist/emcc-arbetssatt.pptx (git-ignored). The owner edits the built file in PowerPoint; building
// again overwrites dist/, so copy the file elsewhere before editing it.
//
//   npm install            once, in this folder (pptxgenjs, pinned in package.json)
//   node arbetssatt.mjs
//
// The two pictures, view-dark.jpg and gmti.jpg, are ../assets/screenshots/'s, which show OpenStreetMap
// (CR-0057); the captions credit it with the address written out (agents/dma.md rule 6).
//
// The figures were counted on 23 November 2026: commits on emc2's main, ADR and CR files on main,
// and the tokens from the Claude Code session logs (the token evidence's tokens.py).
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import pptxgen from "pptxgenjs";
import JSZip from "jszip";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SHOTS = path.join(HERE, "..", "assets", "screenshots");
const OUT = path.join(HERE, "dist", "emcc-arbetssatt.pptx");
const MAP_CREDIT = "Karta: OpenStreetMap, online. Kartdata: © OpenStreetMap-bidragsgivare, openstreetmap.org/copyright.";

// The website's look (marketing/website/src/index.html): near-black sea, dark surfaces, orange route.
const BG = "0B0C0D", SURFACE = "151618", SURFACE2 = "1C1E21", RULE = "33363B";
const INK = "E8EAED", MUTED = "B6BBC1", LABEL = "8F959C", ORANGE = "FF8A1F", ORANGE_INK = "1B1C1E", ORANGE_SOFT = "2B1C0F";
const FONT = "Segoe UI";
const W = 13.333, M = 0.6, CW = W - 2 * M;

const pres = new pptxgen();
pres.layout = "LAYOUT_WIDE";
pres.title = "Så byggdes emcc";
pres.subject = "Arbetssättet bakom emcc: en människa beslutar, Claude Code-agenter bygger";
pres.company = "emcc";
pres.theme = { headFontFace: FONT, bodyFontFace: FONT };

pres.defineSlideMaster({
  title: "EMCC_COVER",
  background: { color: BG },
  objects: [],
});
pres.defineSlideMaster({
  title: "EMCC_CONTENT",
  background: { color: BG },
  margin: [0.5, M, 0.6, M],
  objects: [
    { placeholder: { options: { name: "kicker", type: "body", x: M, y: 0.38, w: CW, h: 0.34, fontFace: FONT, fontSize: 13, bold: true, color: ORANGE, charSpacing: 1.5, margin: 0, valign: "middle" }, text: "" } },
    { placeholder: { options: { name: "title", type: "title", x: M, y: 0.72, w: CW, h: 0.8, fontFace: FONT, fontSize: 34, bold: true, color: INK, margin: 0, align: "left", valign: "middle" }, text: "" } },
    { text: { text: "emcc · www.emcc.dev", options: { x: M, y: 7.02, w: 4, h: 0.3, fontFace: FONT, fontSize: 10, color: LABEL, margin: 0 } } },
  ],
  slideNumber: { x: W - M - 0.6, y: 7.02, w: 0.6, h: 0.3, fontFace: FONT, fontSize: 10, color: LABEL, align: "right" },
});

const content = (kicker, title) => {
  const s = pres.addSlide({ masterName: "EMCC_CONTENT" });
  s.addText(kicker, { placeholder: "kicker" });
  s.addText(title, { placeholder: "title" });
  return s;
};
const card = (s, name, x, y, w, h, soft = false) =>
  s.addShape(pres.shapes.ROUNDED_RECTANGLE, { objectName: name, x, y, w, h, rectRadius: 0.08, fill: { color: soft ? ORANGE_SOFT : SURFACE }, line: { color: soft ? ORANGE : RULE, width: 0.75 } });
const dot = (s, name, label, x, y, d = 0.46) => {
  s.addShape(pres.shapes.OVAL, { objectName: name, x, y, w: d, h: d, fill: { color: ORANGE }, line: { color: ORANGE } });
  s.addText(label, { objectName: `${name} text`, isTextBox: true, x, y, w: d, h: d, fontSize: 15, bold: true, color: ORANGE_INK, align: "center", valign: "middle", margin: 0 });
};
const shot = (s, file, x, y, w, h) => {
  // The screenshots are 1600 × 900; "cover" fills the box and crops the rest.
  s.addImage({ objectName: file, path: path.join(SHOTS, file), x, y, w: h * 16 / 9, h, sizing: { type: "cover", w, h }, altText: "Skärmbild av emcc" });
};

// 1. Title ------------------------------------------------------------------------------------
{
  const s = pres.addSlide({ masterName: "EMCC_COVER" });
  const IX = 6.75;
  shot(s, "view-dark.jpg", IX, 0, W - IX, 7.5);
  s.addText("emcc", { objectName: "Wordmark", isTextBox: true, x: M, y: 0.9, w: 5.6, h: 1.1, fontSize: 72, bold: true, color: INK, margin: 0 });
  s.addText("Extensible Modular Command and Control", { objectName: "Product name", isTextBox: true, x: M, y: 2.0, w: 5.8, h: 0.4, fontSize: 16, color: ORANGE, margin: 0 });
  s.addText("Så byggdes emcc", { objectName: "Talk title", isTextBox: true, x: M, y: 3.0, w: 5.8, h: 0.8, fontSize: 40, bold: true, color: INK, margin: 0 });
  s.addText("Ett militärt ledningssystem byggt av Claude Code-agenter – med en människa som fattar varje beslut", { objectName: "Talk subtitle", isTextBox: true, x: M, y: 3.85, w: 5.7, h: 1.0, fontSize: 18, color: MUTED, margin: 0, valign: "top" });
  s.addText("26 november 2026", { objectName: "Date", isTextBox: true, x: M, y: 5.6, w: 5.6, h: 0.35, fontSize: 14, color: LABEL, margin: 0 });
  s.addText(`Det riktiga gränssnittet, med en påhittad övning. ${MAP_CREDIT}`, { objectName: "Picture caption", isTextBox: true, x: M, y: 6.75, w: 5.8, h: 0.3, fontSize: 10, color: LABEL, margin: 0 });
  s.addNotes(
    "De första tio minuterna visade vad emcc gör. Nu: hur det gick till.\n\n" +
    "emcc är ett koncepttest av ett militärt ledningssystem, C2: en gemensam lägesbild på en karta som alla användare delar live, med länkar till andra system och en simulator. " +
    "Nästan all kod, alla tester och alla dokument är skrivna av Claude Code-agenter. Jag har skrivit kraven och fattat besluten."
  );
}

// 2. The way of working -----------------------------------------------------------------------
{
  const s = content("1 · ARBETSSÄTTET", "Jag beslutar – agenterna bygger");
  const steps = [
    ["Agenten frågar", "Med alternativ och en rekommendation. Den gissar aldrig."],
    ["Jag beslutar", "Varje val, varje ändringsbegäran, varje sammanslagning."],
    ["Agenten bygger", "I sin egen git-gren, bara i de mappar den äger."],
    ["Granskning och test", "Regelgranskning, integrationstest – och jag i webbläsaren."],
    ["Sammanslagning", "Projektledaragenten slår ihop till main när jag har godkänt."],
  ];
  const X = M, Y0 = 1.85, STEP = 0.98;
  steps.forEach(([head, line], i) => {
    const y = Y0 + i * STEP;
    dot(s, `Step ${i + 1}`, String(i + 1), X, y);
    if (i < steps.length - 1) s.addShape(pres.shapes.LINE, { objectName: `Step ${i + 1} link`, x: X + 0.23, y: y + 0.5, w: 0, h: STEP - 0.54, line: { color: RULE, width: 1.5 } });
    s.addText([
      { text: head, options: { fontSize: 18, bold: true, color: INK, breakLine: true } },
      { text: line, options: { fontSize: 14, color: MUTED } },
    ], { objectName: `Step ${i + 1} text`, isTextBox: true, x: X + 0.7, y: y - 0.08, w: 6.3, h: 0.8, margin: 0, valign: "top" });
  });

  const RX = 8.0, RW = W - M - RX;
  card(s, "Card files", RX, 1.85, RW, 2.25);
  s.addText([
    { text: "Agenterna pratar aldrig med varandra", options: { fontSize: 18, bold: true, color: INK, breakLine: true, paraSpaceAfter: 6 } },
    { text: "Allt går via filer i git: statustavlan, ändringsbegäranden, beslut och överlämningsanteckningar. Det som inte är nedskrivet finns inte. Jag för promptarna mellan agenterna för hand.", options: { fontSize: 14, color: MUTED } },
  ], { objectName: "Card files text", isTextBox: true, x: RX + 0.25, y: 2.0, w: RW - 0.5, h: 1.95, margin: 0, valign: "top" });

  card(s, "Card military", RX, 4.3, RW, 2.05, true);
  s.addText([
    { text: "Specialfallet: ett militärt system", options: { fontSize: 18, bold: true, color: ORANGE, breakLine: true, paraSpaceAfter: 6 } },
    { text: "Ledningssystem och Natos standarder – APP-6-symboler, Cursor on Target, STANAG 4607 (markradar) och 4609 (video) – är ovanliga i Claudes träningsdata. Agenterna läser bara öppna dokument, de flesta från Natos NSDD.", options: { fontSize: 14, color: INK } },
  ], { objectName: "Card military text", isTextBox: true, x: RX + 0.25, y: 4.45, w: RW - 0.5, h: 1.8, margin: 0, valign: "top" });
  s.addNotes(
    "Uppsättningen: jag är ägaren och arkitekten. Varje agent är en långlivad Claude Code-session med en roll, egna skrivna instruktioner och ett eget git-worktree.\n\n" +
    "Agenterna fattar inga beslut. När något inte är deras att avgöra stannar de och frågar mig, med alternativ och en rekommendation. Jag svarar, de bygger, det granskas och testas, och först när jag godkänt slår projektledaragenten (MCA) ihop till main.\n\n" +
    "Agenterna pratar aldrig direkt med varandra. Allt går via filer i git. Varje mapp har exakt en ägare; vill någon ändra i någon annans del skrivs en ändringsbegäran som jag beslutar om.\n\n" +
    "Specialfallet: det här är en militär tillämpning. Standarderna – STANAG:ar, alltså Natos standardavtal – finns inte mycket av i träningsdatan. Inga hemliga dokument har använts, bara omärkta och öppna, de flesta från Natos standarddatabas NSDD."
  );
}

// 3. The agents -------------------------------------------------------------------------------
{
  const s = content("2 · AGENTERNA", "Teamet: 11 roller och 21 plugin-agenter");
  const roles = [
    ["ACA", "Arkitekt", "Arkitekturen, arkitekturbesluten och reglerna för alla agenter."],
    ["CDA", "Kärnutvecklare", "Kärnan, serverns Spring Boot-kant och webbskalet."],
    ["PDA", "Plugin-designer", "Datamodellen och plugin-SDK:erna för Java och TypeScript."],
    ["ITA", "Integrationstestare", "Testar hela systemet innan något slås ihop."],
    ["MCA", "Projektledare", "Statustavlan, ändringsbegäranden och sammanslagningar."],
    ["CRA", "Kodgranskare", "Granskar koden och skriver åtgärder per agent."],
    ["SRA", "Säkerhetsgranskare", "Granskar säkerheten, även beroenden mot sårbarhetsdatabaser."],
    ["ESA", "Externa tjänster", "Kör TAK Server, WMS och Keycloak som emcc testas mot."],
    ["UDA", "Dokumentation", "Användarmanualen för operatörer och administratörer."],
    ["DMA", "Design och marknad", "Webbplatsen, GitHub-sidan och presentationer som denna."],
    ["UXA", "Användarupplevelse", "Utseendet och användbarheten i webbgränssnittet."],
  ];
  const COLS = 4, GAP = 0.2, CWD = (CW - (COLS - 1) * GAP) / COLS, CH = 1.12, Y0 = 1.72;
  roles.forEach(([abbr, name, line], i) => {
    const x = M + (i % COLS) * (CWD + GAP), y = Y0 + Math.floor(i / COLS) * (CH + 0.14);
    card(s, `Role ${abbr}`, x, y, CWD, CH);
    s.addText([
      { text: `${abbr}  `, options: { fontSize: 15, bold: true, color: ORANGE } },
      { text: name, options: { fontSize: 15, bold: true, color: INK, breakLine: true } },
      { text: line, options: { fontSize: 12.5, color: MUTED } },
    ], { objectName: `Role ${abbr} text`, isTextBox: true, x: x + 0.18, y: y + 0.12, w: CWD - 0.36, h: CH - 0.22, margin: 0, valign: "top" });
  });
  {
    const i = roles.length, x = M + (i % COLS) * (CWD + GAP), y = Y0 + Math.floor(i / COLS) * (CH + 0.14);
    card(s, "Models", x, y, CWD, CH, true);
    s.addText([
      { text: "Modellerna", options: { fontSize: 15, bold: true, color: ORANGE, breakLine: true } },
      { text: "Opus där ett fel sprider sig, Sonnet mot tydliga specar, Fable för granskning.", options: { fontSize: 12.5, color: INK } },
    ], { objectName: "Models text", isTextBox: true, x: x + 0.18, y: y + 0.12, w: CWD - 0.36, h: CH - 0.22, margin: 0, valign: "top" });
  }

  const PY = Y0 + 3 * (CH + 0.14) + 0.06;
  s.addText([
    { text: "PCA  ", options: { bold: true, color: ORANGE } },
    { text: "en agent per plugin, som bygger och sköter just den:", options: { color: INK } },
  ], { objectName: "PCA heading", isTextBox: true, x: M, y: PY, w: CW, h: 0.32, fontSize: 14, margin: 0 });
  const plugins = ["map-view-2d", "symbology", "draw-symbols", "draw-tactical", "draw-shapes", "layer-panel", "object-list", "bookmarks", "coordinates", "terrain", "basemap-naturalearth", "basemap-osm", "basemap-wms", "cot", "ais", "adsb", "gmti", "nvg", "fmv", "simulator", "uav-simulation"];
  // Flow the chips into rows; the width is estimated from the text (Segoe UI 11 pt ≈ 0.075" a character).
  const CHIP_H = 0.3, CHIP_GAP = 0.1;
  let cx = M, cy = PY + 0.38;
  for (const id of plugins) {
    const label = `PCA-${id}`, w = 0.3 + label.length * 0.075;
    if (cx + w > W - M + 0.001) { cx = M; cy += CHIP_H + 0.08; }
    s.addShape(pres.shapes.ROUNDED_RECTANGLE, { objectName: `Chip ${id}`, x: cx, y: cy, w, h: CHIP_H, rectRadius: 0.15, fill: { color: SURFACE2 }, line: { color: RULE, width: 0.75 } });
    s.addText(label, { objectName: `Chip ${id} text`, isTextBox: true, x: cx, y: cy, w, h: CHIP_H, fontSize: 11, color: INK, align: "center", valign: "middle", margin: 0 });
    cx += w + CHIP_GAP;
  }
  s.addNotes(
    "Elva huvudroller, och en kodagent (PCA) för var och en av de 21 pluginerna. Allt utöver kärnan är en plugin: kartan, symbolerna, länkarna till andra system, simulatorn.\n\n" +
    "Varje agent äger sina mappar och ändrar bara dem. Granskarna CRA och SRA körs på begäran och rapporterar bara till mig.\n\n" +
    "Modellval: Claude Opus där ett misstag sprider sig till alla (arkitekt, kärna, SDK), Claude Sonnet för arbete mot tydliga specifikationer, som de flesta plugins, och Claude Fable för granskningarna."
  );
}

// 4. The figures ------------------------------------------------------------------------------
{
  const s = content("3 · OMFATTNING", "emcc i siffror");
  s.addText("Räknat den 23 november 2026", { objectName: "Counted", isTextBox: true, x: M, y: 1.5, w: 6, h: 0.3, fontSize: 12, color: LABEL, margin: 0 });
  const stats = [
    ["6 664", "commits", "på main"],
    ["23,5", "miljarder tokens", "98 % lästa ur cache"],
    ["66", "arkitekturbeslut", "ADR, 5 av dem ersatta"],
    ["56", "ändringsbegäranden", "CR, var och en beslutad av mig"],
    ["11", "releaser", "M0 till M9.1"],
    ["21", "plugins", "var och en med sin agent"],
  ];
  const COLS = 3, GAP = 0.2, SW = (8.1 - (COLS - 1) * GAP) / COLS, SH = 2.3, Y0 = 2.0;
  stats.forEach(([big, what, sub], i) => {
    const x = M + (i % COLS) * (SW + GAP), y = Y0 + Math.floor(i / COLS) * (SH + 0.2);
    card(s, `Stat ${what}`, x, y, SW, SH);
    s.addText(big, { objectName: `Stat ${what} number`, isTextBox: true, x: x + 0.2, y: y + 0.25, w: SW - 0.4, h: 0.95, fontSize: 48, bold: true, color: ORANGE, margin: 0, valign: "middle" });
    s.addText([
      { text: what, options: { fontSize: 14, bold: true, color: INK, breakLine: true } },
      { text: sub, options: { fontSize: 13, color: MUTED } },
    ], { objectName: `Stat ${what} text`, isTextBox: true, x: x + 0.2, y: y + 1.25, w: SW - 0.4, h: 0.9, margin: 0, valign: "top" });
  });

  const GX = M + 8.1 + 0.35, GW = W - M - GX;
  card(s, "Chart card", GX, Y0, GW, 2 * SH + 0.2);
  s.addChart(pres.charts.BAR, [{ name: "Tokens", labels: ["Opus", "Sonnet", "Fable", "Haiku"], values: [16.87, 6.06, 0.43, 0.12] }], {
    objectName: "Tokens per model", x: GX + 0.15, y: Y0 + 0.15, w: GW - 0.3, h: 3.1,
    barDir: "bar", catAxisOrientation: "maxMin", barGapWidthPct: 45,
    chartColors: [ORANGE], showTitle: true, title: "Tokens per modell, miljarder", titleColor: INK, titleFontSize: 14, titleFontFace: FONT,
    showValue: true, dataLabelPosition: "outEnd", dataLabelColor: INK, dataLabelFontSize: 12, dataLabelFontFace: FONT, dataLabelFormatCode: "0.0",
    catAxisLabelColor: INK, catAxisLabelFontSize: 13, catAxisLabelFontFace: FONT, catAxisLineShow: false,
    valAxisHidden: true, valGridLine: { style: "none" }, catGridLine: { style: "none" }, valAxisMaxVal: 20, showLegend: false,
  });
  s.addText("Av 23,5 miljarder tokens är 65 miljoner text som modellerna skrev. Resten är mest sammanhang som läses om ur cachen vid varje svar.", { objectName: "Chart note", isTextBox: true, x: GX + 0.25, y: Y0 + 3.35, w: GW - 0.5, h: 1.3, fontSize: 13, color: MUTED, margin: 0, valign: "top" });
  s.addNotes(
    "Siffrorna är räknade i dag, 23 november.\n\n" +
    "En ADR är ett arkitekturbeslut med sitt varför; en CR är en ändringsbegäran när någon vill ändra ett fryst kontrakt eller i någon annans del. Båda beslutas av mig.\n\n" +
    "Tokens räknas ur Claude Code-sessionernas loggar. Nästan allt är cache-läsningar: varje gång en agent svarar läser den om hela sitt sammanhang. Det modellerna faktiskt skrev är 65 miljoner tokens.\n\n" +
    "Elva releaser: M0 till M9 och M9.1, en GMTI-rättning den 20 november."
  );
}

// 5. The hurdles ------------------------------------------------------------------------------
{
  const s = content("4 · HINDREN", "Det som var svårt");
  const cols = [
    ["Allt väntar på mig", [
      "Agenterna stannar och frågar i stället för att gissa – så ska det vara.",
      "Hundratals beslut: jag är flaskhalsen, och utan mig står arbetet still.",
      "Det som hjälper: frågor med alternativ och rekommendation, och flera agenter parallellt.",
    ]],
    ["Militära specifikationer", [
      "Ovanliga i träningsdata: agenterna måste läsa standarden, inte minnas den.",
      "GMTI, STANAG 4607: byggt korrekt efter Edition 4 – men mottagarna i bruk väntar sig Edition 3.",
      "Jobbdefinitionen kom fram mer sällan än var 30:e sekund; nu skickas den minst var 20:e.",
      "Det löste min egen kunskap och mina inspelningar av riktig GMTI-data.",
    ]],
    ["Testerna räcker inte hela vägen", [
      "Agenternas tester verifierar: gör koden det specifikationen säger?",
      "Validering – är det rätt för användaren? – kräver en människa.",
      "Svårast är grafik: en symbol eller en fasgräns kan klara testet och ändå se fel ut.",
      "Delvis det militära: rätt svar avgörs av en operatörs öga.",
    ]],
  ];
  const GAP = 0.3, CWD = (CW - 2 * GAP) / 3, Y = 1.75, H = 4.6;
  cols.forEach(([head, items], i) => {
    const x = M + i * (CWD + GAP);
    card(s, `Hurdle ${i + 1}`, x, Y, CWD, H, i === 1);
    dot(s, `Hurdle ${i + 1} number`, String(i + 1), x + 0.25, Y + 0.25);
    s.addText(head, { objectName: `Hurdle ${i + 1} heading`, isTextBox: true, x: x + 0.85, y: Y + 0.18, w: CWD - 1.05, h: 0.6, fontSize: 18, bold: true, color: i === 1 ? ORANGE : INK, margin: 0, valign: "middle" });
    s.addText(items.map((t, j) => ({ text: t, options: { bullet: { indent: 16 }, breakLine: j < items.length - 1, paraSpaceAfter: 9 } })),
      { objectName: `Hurdle ${i + 1} text`, isTextBox: true, x: x + 0.25, y: Y + 0.95, w: CWD - 0.5, h: H - 1.15, fontSize: 14, color: i === 1 ? INK : MUTED, margin: 0, valign: "top" });
  });
  s.addNotes(
    "1. Väntan. Reglerna säger att en agent som inte får besluta ska fråga. Det är rätt, men det gör mig till flaskhalsen: agenterna väntar medan jag sover, jobbar med annat eller läser deras frågor. Det som hjälpt är frågor med färdiga alternativ och en rekommendation, och att flera agenter arbetar parallellt.\n\n" +
    "2. Militära specifikationer. Standarderna finns knappt i träningsdatan, så agenterna måste läsa dokumenten. GMTI – rapporter från markspanande radar, STANAG 4607 – byggdes korrekt efter den öppna Edition 4. Men mottagarna som faktiskt används väntar sig Edition 3; det visste jag, inte agenterna. Ett annat exempel: jobbdefinitionen skickades med nästa dwell efter 30 sekunder och kom därför fram med mer än 30 sekunders mellanrum, över standardens gräns. Nu skickas den minst var 20:e sekund. Båda kom i M9.1. Jag har dessutom sagt att GMTI ut bara kommer från simulatorn: protokollet har för många affärsregler för att vara en generell utgång.\n\n" +
    "3. Test. Agenterna skriver bra tester som verifierar mot specifikationen. Men validering – är det rätt för den som ska använda det – måste en människa göra. Grafik är svårast: en taktisk symbol kan vara tekniskt korrekt enligt testet och ändå se fel ut för en operatör. Jag kontrollerar varje sådan ändring i webbläsaren."
  );
}

// 6. Questions --------------------------------------------------------------------------------
{
  const s = pres.addSlide({ masterName: "EMCC_COVER" });
  const IX = 7.4;
  shot(s, "gmti.jpg", IX, 0, W - IX, 7.5);
  s.addText("Frågor?", { objectName: "Questions", isTextBox: true, x: M, y: 2.2, w: CW, h: 1.4, fontSize: 72, bold: true, color: INK, margin: 0 });
  s.addText([
    { text: "www.emcc.dev", options: { color: ORANGE, bold: true, breakLine: true } },
    { text: "github.com/andreas-emcc/emcc", options: { color: INK, breakLine: true } },
    { text: "andreas@emcc.dev", options: { color: INK } },
  ], { objectName: "Links", isTextBox: true, x: M, y: 3.9, w: 8, h: 1.4, fontSize: 22, margin: 0, valign: "top", paraSpaceAfter: 4 });
  s.addText("emcc är ett demonstrationssystem. Det är inte ett operativt system, skyddar ingen sekretessbelagd information och är inte certifierat för någon användning.", { objectName: "Disclaimer", isTextBox: true, x: M, y: 6.3, w: 6.3, h: 0.7, fontSize: 11, color: LABEL, margin: 0 });
  s.addText(`Simulatorns markradar skickar GMTI, STANAG 4607. Påhittad övning. ${MAP_CREDIT}`, { objectName: "Picture caption", isTextBox: true, x: M, y: 5.6, w: 6.3, h: 0.5, fontSize: 10, color: LABEL, margin: 0 });
  s.addNotes("Källkoden är öppen under Apache 2.0, på GitHub. Webbplatsen har mer om vad emcc gör.");
}

// pptxgenjs writes folder entries into the ZIP, which some cloud services fail to open; drop them.
// (JSZip's remove() of a folder removes its files too, so copy the files into a new ZIP instead.)
const built = await JSZip.loadAsync(await pres.write({ outputType: "nodebuffer" }));
const zip = new JSZip();
for (const [name, entry] of Object.entries(built.files)) if (!entry.dir) zip.file(name, await entry.async("nodebuffer"), { createFolders: false });
fs.mkdirSync(path.dirname(OUT), { recursive: true });
fs.writeFileSync(OUT, await zip.generateAsync({ type: "nodebuffer", compression: "DEFLATE" }));
console.log(`Wrote ${path.relative(HERE, OUT)}`);
