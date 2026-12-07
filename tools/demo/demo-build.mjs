// Builds the private demo build of a release (owner AGI–AGP, 2026-11-24): the release zip unpacked, the
// Sundsvall height data added (the owner's exception to CR-0037 for the demo build only, AGO A), the packaged
// server started once without login, set up through emcc's own endpoints from a demo file, stopped cleanly,
// and zipped again as <release>-demo.zip. The demo build is private: it never goes to GitHub or the website.
//
//   node tools/demo/demo-build.mjs --release <emcc-...zip> [--config tools/demo/demo.json]
//     [--heights <emcc-demo-height-data-sundsvall-...zip>] [--out <folder>] [--keep]
//
// The demo file (tools/demo/demo.json) lists, in order:
//   scenes:     files in tools/demo/ with layers and their units, lines and areas (exercise.json, scenario.json)
//   settings:   per plugin, the top-level settings values to set (the rest are kept), PUT whole
//   documents:  user documents of the local user (bookmarks, the View workspace's setup)
//   simulation: a simulator scenario file (the owner's fmv-gmti), its radar's outputs and the UAV cameras
// A value "$layer:<name>" in settings is replaced by { id, name } of the layer with that name.
// Nothing secret is in the demo build: TLS links name a credential that the owner copies into
// settings/credentials/ by hand (AGK A).
import { spawn } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { basename, dirname, join, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { isWindows, root } from '../lib.mjs';
import { readZipEntries, zipDirectory } from '../zip.mjs';

const LABEL = { policyIdentifier: { name: 'NATO' }, classification: 'UNCLASSIFIED' };
const TIMEOUT_MS = 15_000;

function option(flag) {
  const i = process.argv.indexOf(flag);
  return i < 0 ? undefined : process.argv[i + 1];
}
function fail(message) {
  console.error(`\nFAILED: ${message}`);
  process.exit(1);
}

/** The change request data of one scene object (data model 1.0.0, manual). */
export function objectData(object, layerId) {
  const symbol = { standard: 'APP-6D', sidc: object.sidc };
  const modifiers = {};
  if (object.designation) modifiers.uniqueDesignation = object.designation;
  if (object.direction !== undefined) modifiers.direction = object.direction;
  if (Object.keys(modifiers).length) symbol.modifiers = modifiers;
  const geometry = object.kind === 'unit' ? { type: 'Point', coordinates: object.at }
    : object.kind === 'line' ? { type: 'LineString', coordinates: object.coordinates }
    : object.kind === 'area' ? { type: 'Polygon', coordinates: [[...object.ring, object.ring[0]]] }
    : undefined;
  if (!geometry) throw new Error(`unknown object kind ${object.kind}`);
  return {
    type: object.kind === 'unit' ? 'core.symbol' : 'core.multipoint',
    dataType: 'core.general',
    dataSource: 'manual',
    layerId,
    geometry,
    symbol,
    ...(object.name ? { properties: { name: object.name } } : {}),
    label: LABEL,
  };
}

/** A scene's objects in the shape of tools/demo/scenario.json (symbols with `at` and `name`) or exercise.json. */
export function sceneObjects(layer) {
  if (layer.objects) return layer.objects;
  return (layer.symbols ?? []).map((s) => ({ kind: 'unit', sidc: s.sidc, at: s.at, designation: s.name, direction: s.direction }));
}

/** Replaces "$layer:<name>" anywhere in a settings value by { id, name } of that layer. */
export function resolveLayers(value, layers) {
  if (typeof value === 'string' && value.startsWith('$layer:')) {
    const name = value.slice('$layer:'.length);
    const id = layers.get(name);
    if (!id) throw new Error(`no layer named ${name}`);
    return { id, name };
  }
  if (Array.isArray(value)) return value.map((v) => resolveLayers(v, layers));
  if (value && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, resolveLayers(v, layers)]));
  return value;
}

/** The live picture: sends change requests one at a time and waits for each outcome. */
async function live(base) {
  const socket = new WebSocket(`${base.replace(/^http/, 'ws')}/api/live`);
  const waiting = new Map();
  socket.addEventListener('message', (event) => {
    const message = JSON.parse(String(event.data));
    if (message.type === 'snapshot-begin') { const done = waiting.get(message.subscription); if (done) { waiting.delete(message.subscription); done(message); } return; }
    if (message.type !== 'change-outcome') return;
    const done = waiting.get(message.requestId);
    if (done) { waiting.delete(message.requestId); done(message); }
  });
  await new Promise((ok, ko) => {
    socket.addEventListener('open', ok, { once: true });
    socket.addEventListener('error', () => ko(new Error(`cannot connect to ${base}/api/live`)), { once: true });
  });
  return {
    async create(entityType, data, source, entityId = randomUUID()) {
      const requestId = randomUUID();
      const outcome = await new Promise((ok, ko) => {
        const timer = setTimeout(() => ko(new Error(`no outcome for ${entityType} within ${TIMEOUT_MS} ms`)), TIMEOUT_MS);
        waiting.set(requestId, (m) => { clearTimeout(timer); ok(m); });
        socket.send(JSON.stringify({ type: 'change-request', request: { requestId, entityType, operation: 'create', entityId, data, source: { plugin: source } } }));
      });
      if (outcome.outcome !== 'applied') throw new Error(`${entityType} ${data.name ?? data.symbol?.modifiers?.uniqueDesignation ?? ''}: ${JSON.stringify(outcome)}`);
      return entityId;
    },
    /** The layers the picture holds now (a subscription's snapshot). */
    async layers() {
      const subscription = randomUUID();
      const begin = await new Promise((ok, ko) => {
        const timer = setTimeout(() => ko(new Error('no snapshot within ' + TIMEOUT_MS + ' ms')), TIMEOUT_MS);
        waiting.set(subscription, (m) => { clearTimeout(timer); ok(m); });
        socket.send(JSON.stringify({ type: 'subscribe', subscription }));
      });
      socket.send(JSON.stringify({ type: 'unsubscribe', subscription }));
      return begin.layers;
    },
    close: () => socket.close(),
  };
}

async function call(base, method, path, body) {
  const response = await fetch(`${base}${path}`, {
    method,
    headers: body === undefined ? {} : { 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  if (!response.ok) throw new Error(`${method} ${path} answered ${response.status}: ${text.slice(0, 600)}`);
  return text ? JSON.parse(text) : undefined;
}

/** Replaces every string that is an old id by its new id, everywhere in value (as the simulator's import does). */
export function remapDeep(value, ids) {
  if (typeof value === 'string') return ids.get(value) ?? value;
  if (Array.isArray(value)) return value.map((v) => remapDeep(v, ids));
  if (value && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, remapDeep(v, ids)]));
  return value;
}

/**
 * A simulator scenario file (emcc-simulator-scenario 1) with new ids, as the simulator's own import
 * makes them: layers and objects get new UUIDs, and every reference to them follows. Returns the
 * scenario and the map from the file's ids to the new ones.
 */
export function remapScenario(scenario, newId = randomUUID, existingLayer = () => undefined) {
  if (scenario.format !== 'emcc-simulator-scenario' || scenario.version > 1) throw new Error('not an emcc simulator scenario of version 1');
  const ids = new Map();
  for (const l of scenario.layers) ids.set(l.id, existingLayer(l) ?? newId());
  for (const o of scenario.objects) ids.set(o.id, newId());
  const layers = scenario.layers.map((l) => ({ ...l, id: ids.get(l.id) }));
  const objects = scenario.objects.filter((o) => ids.has(o.layerId)).map((o) => ({
    ...o,
    id: ids.get(o.id),
    layerId: ids.get(o.layerId),
    ...(o.extensions ? { extensions: { ...o.extensions, ...(o.extensions.simulator ? { simulator: remapDeep(o.extensions.simulator, ids) } : {}) } } : {}),
    ...(o.relations ? { relations: o.relations.filter((r) => ids.has(r.objectId)).map((r) => ({ kind: r.kind, objectId: ids.get(r.objectId) })) } : {}),
  }));
  const sensors = scenario.simulator.sensors.filter((x) => ids.has(x.platform)).map((x) => ({ platform: ids.get(x.platform), settings: x.settings }));
  return { scenario: { ...scenario, layers, objects, simulator: { outputs: scenario.simulator.outputs, sensors } }, ids };
}

const without = (value, keys) => Object.fromEntries(Object.entries(value).filter(([k]) => !keys.includes(k)));

/** The one offered output whose id contains text; offered is a list of ids or of { id }. */
export function pickOutput(offered, text, what) {
  const found = offered.map((o) => (typeof o === 'string' ? o : o.id)).filter((id) => typeof id === 'string' && id.includes(text));
  if (found.length !== 1) throw new Error(`${what}: ${found.length} offered outputs match ${text} (${JSON.stringify(offered)})`);
  return found[0];
}

/** Loads the simulation: the scenario into the Simulation workspace, its sensors, and the cameras. */
async function seedSimulation(base, picture, simulation, configDir, summary) {
  const file = JSON.parse(readFileSync(join(configDir, simulation.scenario), 'utf8'));
  // The simulator makes an empty layer "Simulation" on its first start: a layer of the file with the
  // same workspace and name is that one, the others are made.
  const existing = (await picture.layers()).filter((l) => l.workspace === 'simulator.simulation');
  const { scenario, ids } = remapScenario(file, randomUUID, (l) => existing.find((e) => e.name === l.name)?.id);
  for (const l of scenario.layers) if (!existing.some((e) => e.id === l.id)) await picture.create('layer', without(l, ['id', 'locked']), 'simulator', l.id);
  // Routes last: the simulator takes an id that is no track of the simulation off a route at once.
  const routes = (o) => o.dataType === 'simulator.route';
  for (const o of [...scenario.objects.filter((o) => !routes(o)), ...scenario.objects.filter(routes)]) {
    await picture.create('object', without(o, ['id']), 'simulator', o.id);
  }
  const offeredSensorOutputs = await call(base, 'GET', '/api/plugins/simulator/sensors').then((r) => r.channels ?? []);
  const sensors = scenario.simulator.sensors.map((x) => ({
    platform: x.platform,
    settings: { ...x.settings, outputs: (simulation.sensorOutputs ?? []).map((link) => pickOutput(offeredSensorOutputs, link, 'the radar')) },
  }));
  await call(base, 'POST', '/api/plugins/simulator/scenario-state', { mode: 'new', outputs: scenario.simulator.outputs, sensors });
  summary.push(`simulation ${simulation.scenario}: ${scenario.layers.length} layers, ${scenario.objects.length} objects, ${sensors.length} sensors`);
  const offeredCameraOutputs = (await call(base, 'GET', '/api/plugins/uav-simulation/cameras')).outputs ?? [];
  for (const camera of simulation.cameras ?? []) {
    const body = remapDeep(without(camera, ['outputLink', 'start']), ids); // a camera starts stopped after a restart
    if (camera.outputLink) body.output = pickOutput(offeredCameraOutputs, camera.outputLink, 'the camera');
    const made = await call(base, 'POST', '/api/plugins/uav-simulation/cameras', body);
    if (camera.start) await call(base, 'POST', `/api/plugins/uav-simulation/cameras/${made.id}/start`, {});
    summary.push(`camera on ${camera.platform} to ${body.output ?? 'no output'}${camera.start ? ', started' : ''}`);
  }
}

/** Sets the demo up on the running server at base; returns a summary. */
export async function seedDemo(base, config, configDir) {
  const summary = [];
  const layers = new Map();
  const picture = await live(base);
  try {
    for (const file of config.scenes ?? []) {
      const scene = JSON.parse(readFileSync(join(configDir, file), 'utf8'));
      let objects = 0;
      for (const layer of scene.layers) {
        const id = await picture.create('layer', { name: layer.name, drawOrder: layer.drawOrder, visible: true, label: LABEL }, scene.source ?? 'demo-scenario');
        layers.set(layer.name, id);
        for (const object of sceneObjects(layer)) {
          await picture.create('object', objectData(object, id), scene.source ?? 'demo-scenario');
          objects++;
        }
      }
      summary.push(`${file}: ${scene.layers.length} layers, ${objects} objects`);
    }
    for (const [plugin, values] of Object.entries(config.settings ?? {})) {
      const current = await call(base, 'GET', `/api/settings/plugins/${plugin}`);
      const next = { ...current.values, ...resolveLayers(values, layers) };
      await call(base, 'PUT', `/api/settings/plugins/${plugin}`, next);
      summary.push(`settings ${plugin}: ${Object.keys(values).join(', ')}`);
    }
    if (config.simulation) await seedSimulation(base, picture, config.simulation, configDir, summary);
  } finally {
    picture.close();
  }
  for (const doc of config.documents ?? []) {
    await call(base, 'PUT', `/api/user-documents/${doc.namespace}/${doc.name}`, doc.content);
    summary.push(`document ${doc.namespace}/${doc.name}`);
  }
  return summary;
}

function freePort() {
  return new Promise((ok, ko) => {
    const server = createServer();
    server.unref();
    server.on('error', ko);
    server.listen(0, '127.0.0.1', () => { const { port } = server.address(); server.close(() => ok(port)); });
  });
}

/** Unpacks a zip's entries below folder, without the zip's own top folder when strip is true. */
function unpack(zipFile, folder, strip) {
  let n = 0;
  for (const entry of readZipEntries(readFileSync(zipFile))) {
    if (entry.name.endsWith('/')) continue;
    const name = strip ? entry.name.slice(entry.name.indexOf('/') + 1) : entry.name;
    const target = resolve(folder, name);
    if (!target.startsWith(resolve(folder) + sep)) throw new Error(`${basename(zipFile)}: the entry ${entry.name} is outside its folder`);
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, entry.read());
    n++;
  }
  return n;
}

async function main() {
  const releaseZip = option('--release');
  if (!releaseZip || !existsSync(releaseZip)) fail('--release <emcc-...zip> is needed');
  const configFile = resolve(option('--config') ?? join(root, 'tools', 'demo', 'demo.json'));
  const config = JSON.parse(readFileSync(configFile, 'utf8'));
  const heightsZip = option('--heights');
  const out = resolve(option('--out') ?? join(root, 'releases'));
  const name = `${basename(releaseZip, '.zip')}-demo`;
  const stage = join(root, 'build', 'demo', name);
  rmSync(stage, { recursive: true, force: true });
  mkdirSync(stage, { recursive: true });
  console.log(`==> ${name}: ${unpack(releaseZip, stage, true)} files from ${basename(releaseZip)}`);
  if (heightsZip) console.log(`    ${unpack(heightsZip, stage, false)} files from ${basename(heightsZip)} (the Sundsvall heights, AGO A)`);

  const port = await freePort();
  const base = `http://127.0.0.1:${port}`;
  const java = join(stage, 'runtime', 'bin', isWindows ? 'java.exe' : 'java');
  const args = ['-Dspring.profiles.active=dev', '-jar', 'app/emc2-app.jar', '--emc2.login.mode=none', '--emc2.web.root=web',
    '--emc2.plugins.directory=plugins', '--emc2.data.directory=data', `--server.port=${port}`];
  console.log(`==> the packaged server on port ${port}`);
  const server = spawn(java, args, { cwd: stage, stdio: ['ignore', 'pipe', 'pipe'] });
  let log = '';
  server.stdout.on('data', (d) => { log += d; });
  server.stderr.on('data', (d) => { log += d; });
  const exited = new Promise((ok) => server.on('exit', (code) => ok(code)));
  try {
    const deadline = Date.now() + 120_000;
    for (;;) {
      if (server.exitCode !== null) throw new Error('the packaged server stopped while starting');
      try { if ((await fetch(`${base}/api/health`)).ok) break; } catch { /* not up yet */ }
      if (Date.now() > deadline) throw new Error('the packaged server did not start within 120 s');
      await new Promise((wait) => setTimeout(wait, 500));
    }
    for (const line of await seedDemo(base, config, dirname(configFile))) console.log(`    ${line}`);
    if (process.argv.includes('--keep')) {
      console.log(`==> kept running at ${base}; stop it with POST ${base}/api/dev/stop`);
      return;
    }
    const stop = await fetch(`${base}/api/dev/stop`, { method: 'POST' });
    if (stop.status !== 202) throw new Error(`the stop answered ${stop.status}`);
    const code = await Promise.race([exited, new Promise((wait) => setTimeout(() => wait('timeout'), 60_000))]);
    if (code === 'timeout') throw new Error('the packaged server did not stop within 60 s');
  } catch (e) {
    server.kill();
    console.error(log.split('\n').slice(-40).join('\n'));
    fail(e.message);
  }
  const errors = log.split('\n').filter((l) => / ERROR /.test(l));
  if (errors.length) console.log(`    note: ${errors.length} ERROR lines in the log (links to services that were not running are expected):\n      ${errors.slice(0, 5).join('\n      ')}`);
  rmSync(join(stage, 'logs'), { recursive: true, force: true });
  writeFileSync(join(stage, 'DEMO.txt'), (config.readme ?? []).join(isWindows ? '\r\n' : '\n') + (isWindows ? '\r\n' : '\n'));
  mkdirSync(out, { recursive: true });
  const zipFile = join(out, `${name}.zip`);
  zipDirectory(stage, zipFile, name);
  console.log(`==> ${zipFile}`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) await main();
