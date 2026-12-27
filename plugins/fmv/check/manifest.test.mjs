// fmv's manifest (brief sections 3 and 5; criteria 1, 5, 8, 10 and 19): valid against the SDK's plugin manifest schema,
// the two data types and the field set (`manual: false`, no expiry, brief F2), the relation kind, the link form's
// groups and hints (SDK 1.8.0 part D, checked by the web SDK's settingsHintsProblem), the multicast link's required
// interface, and the icon Video (CR-0044 E4).
// Run by `node tools/test.mjs`, or alone: node --test plugins/fmv/check/manifest.test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

// Ajv 8 is a dev dependency of model/ (the root has Ajv 6, for eslint): resolve it from there, as the data model's tests do.
const here = dirname(fileURLToPath(import.meta.url));
const model = join(here, '..', '..', '..', 'model');
const modelRequire = createRequire(join(model, 'package.json'));
const Ajv2020 = modelRequire('ajv/dist/2020.js');
const addFormats = modelRequire('ajv-formats');
const read = (p) => JSON.parse(readFileSync(p, 'utf8'));

const manifest = read(join(here, '..', 'plugin.json'));
const webSdk = join(here, '..', '..', '..', 'web', 'plugin-sdk');
const sdkVersion = read(join(webSdk, 'package.json')).version;

const validator = () => {
  const ajv = new Ajv2020({ strict: true, strictTuples: false, strictRequired: false, allowUnionTypes: true, allErrors: true });
  addFormats(ajv);
  for (const f of readdirSync(join(model, 'schemas')).filter((f) => f.endsWith('.json'))) ajv.addSchema(read(join(model, 'schemas', f)));
  const validate = ajv.getSchema('urn:emc2:schema:plugin-manifest');
  assert.ok(validate.schema.description.includes(`SDK ${sdkVersion} (PDA)`), `the schema is SDK ${sdkVersion}'s`);
  return { ajv, validate };
};

test('criterion 78: the manifest is valid against the SDK\'s plugin manifest schema and needs SDK 1.14.0 (the server services, CR-0067; before: the plugin cache, 1.13.0, the models in the compute task, 1.11.0, and the GeoTIFF calls and the drawn fields, 1.10.0)', () => {
  const { validate } = validator();
  assert.ok(validate(manifest), JSON.stringify(validate.errors, null, 1));
  assert.equal(manifest.sdkVersion, '^1.14.0');
  const [major, minor] = sdkVersion.split('.').map(Number);
  assert.ok(major === 1 && minor >= 14, `^1.14.0 accepts the SDK ${sdkVersion}`);
  // M12 F2 (function 51): it uses terrain.heights, softly: not in dependsOn
  assert.deepEqual(manifest.serverServices.uses.map((u) => [u.service, u.version]), [['terrain.heights', '^1.0.0']]);
  assert.ok(manifest.serverServices.uses[0].reason.length > 0);
  assert.equal(manifest.dependsOn, undefined);
  assert.equal(manifest.category, 'data-links');
  assert.deepEqual(manifest.permissions, ['plugin.fmv.view']);
});

test('criterion 5: both data types are made by the plugin only, have no expiry, and the camera names the field set fmv.camera', () => {
  const types = Object.fromEntries(manifest.dataTypes.map((t) => [t.id, t]));
  assert.deepEqual(Object.keys(types), ['fmv.camera', 'fmv.field-of-view']);
  assert.deepEqual(types['fmv.camera'].fieldSets, ['camera']);
  assert.equal(types['fmv.field-of-view'].fieldSets, undefined);
  for (const t of Object.values(types)) {
    assert.equal(t.manual, false, t.id);
    assert.deepEqual(t.defaults, {}, `${t.id}: no expiry by default (F2)`);
  }
  const set = manifest.fieldSets.find((s) => s.id === 'camera');
  const declared = new Set(manifest.fields.map((f) => f.name));
  assert.ok(set.fields.every((f) => declared.has(f)), 'every field of the set is declared');
  assert.ok(manifest.fields.every((f) => f.editableByOthers === undefined), 'read only for others (ADR-0050)');
});

test('the relation kind fmv.view is a dotted 1 px line in #FFD400, off until a user turns it on', () => {
  assert.deepEqual(manifest.relationKinds, [
    { id: 'fmv.view', label: 'FMV camera and view', line: { strokeColor: '#FFD400', strokeWidth: 1, strokeDash: 'dot' }, defaultOn: false },
  ]);
});

test('criterion 1: the link form has Connection, Quality (M10 F10), Video, Picture, Classification and Advanced (folded), and a multicast link needs its group and interface', async () => {
  const { settingsHintsProblem, settingsTextProblem, formSections, itemName, itemColumns, itemWords, pluginIcon, PLUGIN_ICONS } = await import(
    pathToFileURL(join(webSdk, 'src', 'settings-form.ts')).href
  );
  assert.equal(settingsHintsProblem(manifest.settings), null);
  assert.equal(settingsTextProblem(manifest.settings), null, 'every setting has a title and a description (SDK 1.9.0 point 1, X1; B4)');
  assert.equal(manifest.icon, 'Video');
  assert.ok(Object.hasOwn(PLUGIN_ICONS, manifest.icon) && pluginIcon(manifest.icon) !== null, 'the icon is in the SDK\'s list (CR-0044 E4)');
  const links = manifest.settings.properties.links;
  assert.equal(itemName(links, { name: 'FMV link 1' }, 0, true), 'FMV link 1', 'a row is named by its link');
  assert.equal(itemName(links, {}, 0, false), 'New link');
  assert.deepEqual(itemColumns(links), ['direction', 'mode', 'port']);
  assert.equal(itemWords(links).noun, 'link');
  assert.deepEqual(formSections(links.items).map((s) => [s.label, s.folded === true]),
    [[null, false], ['Connection', false], ['Quality', false], ['Video', false], ['Picture', false], ['Classification', false], ['Advanced', true]]);
  assert.deepEqual(links.items.properties.cameraSymbol['x-emc2'], { hint: 'A 20-digit APP-6D code', visibleWhen: { property: 'direction', in: ['in'] } });

  const { ajv } = validator();
  ajv.addKeyword('x-emc2'); // an annotation, as the data model's examples declare it
  const validate = ajv.compile({ ...links.items, $schema: undefined });
  assert.ok(validate({ name: 'FMV link 1', port: 5000 }), 'a unicast link: a name and a port');
  assert.ok(!validate({ name: 'FMV link 1' }), 'a port is required');
  assert.ok(!validate({ name: 'cam', port: 5000, mode: 'multicast', group: '239.1.2.3' }), 'a multicast link without its interface');
  assert.ok(validate({ name: 'cam', port: 5000, mode: 'multicast', group: '239.1.2.3', interface: 'eth0' }));
  assert.ok(!validate({ name: 'cam', port: 5000, staleSeconds: 1 }) && !validate({ name: 'cam', port: 5000, staleSeconds: 301 }), 'staleSeconds is 2 to 300');
  assert.ok(!validate({ name: 'cam', port: 5000, cameraSymbol: '1003' }) && !validate({ name: 'cam', port: 5000, fovColour: 'yellow' }));
  const defaults = Object.fromEntries(Object.entries(links.items.properties).filter(([, p]) => 'default' in p).map(([k, p]) => [k, p.default]));
  assert.deepEqual(defaults, {
    enabled: true, direction: 'in', mode: 'udp', ttl: 1, cameraSymbol: '10030100001103002000', cameraIdentity: 'friend', fovColour: '#FFD400',
    classification: 'map', classificationNames: ['UNCLASSIFIED', 'RESTRICTED', 'CONFIDENTIAL', 'SECRET', 'COSMIC TOP SECRET'], time: 'received',
    staleSeconds: 10, bitrate: 4, keyframeSeconds: 1, metadataEvery: 1, maxRate: 20, sampling: 'bilinear', haze: true,
    degraded: { enabled: false, haze: 50, noise: 30 }, bitErrors: { enabled: false, every: 15, jitter: 3, blocks: 3, seed: 1 }, classifyingCountry: '//NATO',
  }, 'the brief\'s defaults (section 5, F1, F4, F5; section 10.2, O1, O8, O9; M9.2 F4 and F5, ADR-0066 points 1 and 2)');
});

test('criterion 24 and O1: an output link needs only a name, so a new one has no destination; a multicast one with a group needs its interface', () => {
  const { ajv } = validator();
  ajv.addKeyword('x-emc2');
  const validate = ajv.compile({ ...manifest.settings.properties.links.items, $schema: undefined });
  assert.ok(validate({ name: 'UAV North', direction: 'out' }), 'no address, no port: no destination');
  assert.ok(validate({ name: 'UAV North', direction: 'out', mode: 'udp', address: '127.0.0.1', port: 15200, bitrate: 6, metadataEvery: 5 }));
  // M10 function 30: an emptied address is left out (the form omits an empty field; "" itself is refused), so the link sends to 127.0.0.1
  assert.ok(validate({ name: 'UAV North', direction: 'out', mode: 'udp', port: 15200 }), 'a port and no address');
  assert.ok(!validate({ name: 'UAV North', direction: 'out', mode: 'udp', address: '', port: 15200 }), 'an empty string is no address');
  assert.ok(!validate({ name: 'UAV North', direction: 'out', mode: 'multicast', group: '239.1.2.3', port: 15200 }), 'a group without its interface');
  assert.ok(validate({ name: 'UAV North', direction: 'out', mode: 'multicast', group: '239.1.2.3', interface: 'eth0', port: 15200, ttl: 4 }));
  assert.ok(!validate({ name: 'UAV North', direction: 'out', ttl: 33 }) && !validate({ name: 'UAV North', direction: 'out', bitrate: 21 }));
  assert.ok(!validate({ name: 'UAV North', direction: 'out', classifyingCountry: 'NATO' }), '// and 1 to 4 letters');
  // M9.2 F4: the degraded camera, haze and noise 0 to 100 %, nothing else in it
  assert.ok(validate({ name: 'UAV North', direction: 'out', degraded: { enabled: true, haze: 80, noise: 0 } }));
  assert.ok(!validate({ name: 'UAV North', direction: 'out', degraded: { enabled: true, haze: 101 } }), 'haze above 100 %');
  assert.ok(!validate({ name: 'UAV North', direction: 'out', degraded: { enabled: true, blur: 2 } }), 'an unknown member');
  // M9.2 F5: the bit errors
  assert.ok(validate({ name: 'UAV North', direction: 'out', bitErrors: { enabled: true, every: 30, jitter: 5, blocks: 8, seed: 123 } }));
  assert.ok(!validate({ name: 'UAV North', direction: 'out', bitErrors: { enabled: true, every: 1 } }), 'every below 2 s');
  assert.ok(!validate({ name: 'UAV North', direction: 'out', bitErrors: { enabled: true, blocks: 2.5 } }), 'blocks a whole number');
  assert.ok(!validate({ name: 'UAV North', direction: 'out', bitErrors: { enabled: true, packets: 3 } }), 'the packet version is gone');
  assert.ok(!validate({ name: 'UAV North', direction: 'out', bitErrors: { enabled: true, seed: -1 } }), 'a seed below 0');
  const settings = manifest.settings.properties;
  assert.equal(settings.imageryFolder.default, '%emcc%/settings/imagery');
  // M12 F2 (functions 52 and 54): no terrain folder; the wall's limit, 4 by default, 1 to 4 (the owner's AWS B)
  assert.equal(settings.terrainFolder, undefined);
  assert.deepEqual(manifest.folders.map((f) => [f.id, f.setting]), [['imagery', '/imageryFolder']]);
  assert.deepEqual([settings.wallMaxVideos.title, settings.wallMaxVideos.type, settings.wallMaxVideos.default, settings.wallMaxVideos.minimum, settings.wallMaxVideos.maximum],
    ['Videos on a wall', 'integer', 4, 1, 4]);
  const settingsAjv = validator().ajv;
  settingsAjv.addKeyword('x-emc2'); // an annotation, as the data model's examples declare it
  const check = settingsAjv.compile({ ...manifest.settings, $schema: undefined });
  const defaults = Object.fromEntries(Object.entries(settings).map(([k, v]) => [k, v.default]));
  assert.ok(check({ ...defaults, terrainFolder: '%emcc%/settings/terrain' }), 'a stored M11 terrainFolder still passes: ' + JSON.stringify(check.errors));
  for (const n of [1, 4]) assert.ok(check({ ...defaults, wallMaxVideos: n }), `${n} videos`);
  for (const n of [0, 5, 2.5]) assert.ok(!check({ ...defaults, wallMaxVideos: n }), `${n} videos refused`);
  assert.deepEqual(manifest.compute.threads, 8, 'O3');
});

test('criterion 22: the manifest declares camera-pose; uav-simulation\'s example pose passes it, a wrong one does not', () => {
  assert.deepEqual(manifest.channelKinds.map((k) => [k.name, k.title]), [['camera-pose', 'Camera pose'], ['vehicle-video', 'Vehicle video']]);
  const { ajv } = validator();
  const validate = ajv.compile(manifest.channelKinds[0].payload);
  const pose = {
    camera: '0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b57',
    time: '2026-11-16T10:15:30.040Z',
    platform: { position: [17.3, 62.4, 1000], heading: 45, pitch: 0, roll: 0, name: 'Hawk 1' },
    pointing: { azimuth: 90, depression: 30, roll: 0 },
    fieldOfView: { horizontal: 20, vertical: 11.33 },
    frame: { width: 1280, height: 720, rate: 25 },
    mission: 'RECCE NORTH',
  };
  assert.ok(validate(pose), JSON.stringify(validate.errors));
  const { platform: { name, ...unnamed }, mission, ...rest } = pose;
  assert.ok(validate({ ...rest, platform: unnamed }), 'platform.name and mission are optional');
  const wrong = (patch) => !validate(structuredClone({ ...pose, ...patch }));
  assert.ok(wrong({ pointing: { azimuth: 90, depression: 91, roll: 0 } }), 'depression 91');
  assert.ok(wrong({ frame: { width: 1000, height: 720, rate: 25 } }), 'width 1000');
  assert.ok(wrong({ frame: { width: 1280, height: 1080, rate: 25 } }), '1280 × 1080 is no frame size');
  assert.ok(wrong({ zoom: 2 }), 'an unknown member');
  assert.ok(wrong({ platform: { ...pose.platform, colour: 'red' } }), 'an unknown member inside');
  assert.ok(wrong({ platform: { ...pose.platform, position: [17.3, 62.4] } }) && wrong({ platform: { ...pose.platform, position: [200, 62.4, 0] } }));
  assert.ok(wrong({ pointing: { azimuth: 360, depression: 0, roll: 0 } }), 'azimuth below 360');
  assert.ok(wrong({ camera: 'not-a-uuid' }));
  // CR-0055 point 2 (brief 10.1 point 1, M9.2): an optional boolean `overlay`, absent meaning false
  assert.ok(validate({ ...pose, overlay: true }) && validate({ ...pose, overlay: false }), 'overlay true or false');
  assert.ok(wrong({ overlay: 'yes' }) && wrong({ overlay: 1 }), 'overlay of another type');
  assert.ok(!manifest.channelKinds[0].payload.required.includes('overlay'), 'overlay is optional');
});

test('criterion 101 (M12 F5, function 62): the manifest declares vehicle-video; an announcement passes it, a port outside 1024 to 65535, a missing on or source and a host do not', () => {
  const kind = manifest.channelKinds.find((k) => k.name === 'vehicle-video');
  assert.equal(kind.title, 'Vehicle video');
  assert.match(kind.description, /127\.0\.0\.1 at the port/);
  assert.deepEqual(kind.payload.required, ['source', 'name', 'port', 'on']);
  const { ajv } = validator();
  const validate = ajv.compile(kind.payload);
  const item = { source: 'mavlink', name: 'Hawk 1', port: 5600, on: true };
  assert.ok(validate(item), JSON.stringify(validate.errors));
  assert.ok(validate({ ...item, on: false }), 'a withdrawal (L1)');
  assert.ok(validate({ ...item, port: 1024 }) && validate({ ...item, port: 65535 }));
  const wrong = (patch) => !validate({ ...item, ...patch });
  assert.ok(wrong({ port: 80 }) && wrong({ port: 70000 }) && wrong({ port: 1023 }) && wrong({ port: 5600.5 }), 'ports outside 1024 to 65535');
  const { on, ...noOn } = item;
  const { source, ...noSource } = item;
  assert.ok(!validate(noOn) && !validate(noSource), 'on and source are required');
  assert.ok(wrong({ host: '10.0.0.9' }), 'never a host (ADR-0030 point 2)');
  assert.ok(wrong({ source: 'Mav Link' }) && wrong({ name: '' }) && wrong({ name: 'x'.repeat(129) }));
});

test("criterion 57 (CR-0059 part 3, function 39): the pose's optional objects, 0 to 32 tracks, each with its id, symbol, position, heading and label", () => {
  const { ajv } = validator();
  const validate = ajv.compile(manifest.channelKinds[0].payload);
  const pose = {
    camera: '0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b57',
    time: '2026-11-16T10:15:30.040Z',
    platform: { position: [17.3, 62.4, 1000], heading: 45, pitch: 0, roll: 0 },
    pointing: { azimuth: 90, depression: 30, roll: 0 },
    fieldOfView: { horizontal: 20, vertical: 11.33 },
    frame: { width: 1280, height: 720, rate: 25 },
  };
  const ground = { id: '0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b60', symbol: { standard: 'APP-6D', sidc: '10061500001202000000' },
    position: [17.31, 62.38], heading: 270, label: { policy: 'NATO', classification: 'UNCLASSIFIED' } };
  const air = { id: '0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b61', symbol: { standard: 'APP-6E', sidc: '100601000011020000000000000000' },
    position: [17.32, 62.39, 300], heading: 0, label: { policy: 'NATO', classification: 'RESTRICTED' } };
  assert.ok(validate({ ...pose, objects: [ground, air] }), JSON.stringify(validate.errors));
  assert.ok(validate({ ...pose, objects: [] }), 'an empty list: the checkbox on, no track kept');
  assert.ok(!manifest.channelKinds[0].payload.required.includes('objects'), 'objects is optional: the checkbox off sends none');
  const wrong = (track) => !validate(structuredClone({ ...pose, objects: [track] }));
  assert.ok(!validate({ ...pose, objects: Array.from({ length: 33 }, () => ground) }), '33 tracks');
  assert.ok(validate({ ...pose, objects: Array.from({ length: 32 }, () => ground) }), '32 tracks');
  assert.ok(wrong({ ...ground, name: 'T-72' }), 'an unknown member');
  assert.ok(wrong({ ...ground, symbol: { ...ground.symbol, colour: 'red' } }) && wrong({ ...ground, label: { ...ground.label, categories: [] } }), 'an unknown member inside');
  assert.ok(wrong({ ...ground, symbol: { standard: 'APP-6B', sidc: '10061500001202000000' } }), 'APP-6B');
  assert.ok(wrong({ ...ground, symbol: { standard: 'APP-6D', sidc: '100615000012020' } }), 'a SIDC of 15 digits');
  assert.ok(wrong({ ...ground, symbol: { standard: 'APP-6D', sidc: '100615000012020000001' } }), 'a SIDC of 21 digits');
  assert.ok(wrong({ ...ground, symbol: { standard: 'APP-6D', sidc: '1006150000120200000X' } }), 'a SIDC with a letter');
  assert.ok(wrong({ ...ground, id: 'not-a-uuid-not-a-uuid-not-a-uuid-123' }), 'an id that is not a UUID');
  assert.ok(wrong({ ...ground, position: [17.31, 62.38, 0, 1] }) && wrong({ ...ground, position: [17.31] }), 'four numbers, or one');
  assert.ok(wrong({ ...ground, position: [200, 62.38] }) && wrong({ ...ground, position: [17.31, 91] }) && wrong({ ...ground, position: [17.31, 62.38, 20001] }));
  assert.ok(wrong({ ...ground, heading: 360 }) && wrong({ ...ground, heading: -1 }), 'heading 0 to below 360');
  assert.ok(wrong({ ...ground, label: { policy: 'NATO', classification: '' } }) && wrong({ ...ground, label: { policy: 'NATO' } }), "the label's policy and classification");
  for (const key of ['id', 'symbol', 'position', 'heading', 'label']) {
    const { [key]: _, ...without } = ground;
    assert.ok(wrong(without), `${key} is required`);
  }
});

test('criterion 19 and 10.2 point 8: internet with no default host (the WMS, owner AAA A), and connections both ways', () => {
  assert.deepEqual(manifest.internet.hosts, [], 'no host is contacted by default (CR-0022)');
  assert.match(manifest.internet.reason, /WMS/);
  assert.deepEqual(manifest.connections.map((c) => [c.kinds, c.direction]), [[['udp', 'multicast'], 'both']]);
});

test('10.5 point 17: the plugin-wide wms settings, off by default, with the brief\'s fields and ranges', () => {
  const wms = manifest.settings.properties.wms;
  assert.deepEqual(Object.keys(wms.properties),
    ['enabled', 'url', 'layer', 'crs', 'format', 'tilePixels', 'metresPerPixel', 'requestsAtOnce', 'source', 'licence', 'token', 'cacheMegabytes']);
  assert.deepEqual(wms.default,
    { enabled: false, crs: 'EPSG:3006', format: 'image/jpeg', tilePixels: 256, metresPerPixel: 1, requestsAtOnce: 8, cacheMegabytes: 250 });
  const { ajv } = validator();
  ajv.addKeyword('x-emc2');
  const validate = ajv.compile({ ...wms, $schema: undefined });
  const ok = { enabled: true, url: 'https://example.org/wms', layer: 'ortofoto', crs: 'EPSG:3006', format: 'image/jpeg',
    tilePixels: 256, metresPerPixel: 1, source: 'Example', licence: 'CC0-1.0', token: 'lm' };
  assert.ok(validate(ok), JSON.stringify(validate.errors));
  assert.ok(validate(wms.default), 'the default is valid');
  const wrong = (patch) => !validate({ ...ok, ...patch });
  assert.ok(wrong({ url: 'ftp://example.org/wms' }) && wrong({ url: 'https://example.org/wms?SERVICE=WMS' }), 'http or https, no parameters');
  assert.ok(wrong({ url: 'https://user:secret@example.org/wms' }), 'no user name or password in the url');
  assert.ok(wrong({ url: 'https://example.org/a|b' }) && wrong({ url: 'https://example.org/a"b' }), 'no character a URI refuses');
  assert.ok(validate({ ...ok, url: 'http://localhost:8080/geoserver/wms' }));
  assert.ok(validate({ ...ok, crs: 'EPSG:3857' }), 'M11 function 47: Web Mercator');
  assert.ok(wrong({ crs: 'EPSG:900913' }) && wrong({ crs: 'EPSG:102100' }), 'W3: only the code EPSG:3857');
  assert.ok(wrong({ format: 'image/gif' }) && wrong({ tilePixels: 300 }));
  assert.ok(wrong({ metresPerPixel: 0.2 }) && wrong({ metresPerPixel: 11 }), '0.25 to 10');
  assert.ok(wrong({ token: 'Bearer abc def' }), 'a credential\'s name, never a token');
  assert.ok(wrong({ zoom: 2 }), 'no other member');
  // M10's F2 (function 31): a source and a licence may be empty
  assert.ok(validate({ ...ok, source: '', licence: '' }), JSON.stringify(validate.errors));
  assert.ok(wrong({ source: 'x'.repeat(257) }) && wrong({ licence: 'x'.repeat(257) }), 'at most 256 characters');
});

test('M11 functions 46 to 49, criteria 67, 73 and 74: the CRSs, requests at a time 1 to 12 (8), the cache at least 10 MB (250) with no upper limit, drawn by fmv', () => {
  const wms = manifest.settings.properties.wms;
  const { ajv } = validator();
  ajv.addKeyword('x-emc2');
  const validate = ajv.compile({ ...wms, $schema: undefined });
  const ok = { enabled: true, url: 'https://example.org/wms', layer: 'ortofoto' };
  const valid = (patch) => validate({ ...ok, ...patch });
  assert.ok(valid({ requestsAtOnce: 1 }) && valid({ requestsAtOnce: 8 }) && valid({ requestsAtOnce: 12 }), JSON.stringify(validate.errors));
  assert.ok(!valid({ requestsAtOnce: 0 }) && !valid({ requestsAtOnce: 13 }) && !valid({ requestsAtOnce: 4.5 }), 'criterion 67: 0 and 13 refused');
  assert.ok(valid({ cacheMegabytes: 10 }) && valid({ cacheMegabytes: 102400 }), 'criterion 73: 100 GB accepted');
  assert.ok(!valid({ cacheMegabytes: 9 }) && !valid({ cacheMegabytes: 250.5 }), 'criterion 73: 9 refused, whole MB');
  const size = wms.properties.cacheMegabytes;
  assert.equal(size.type, 'integer');
  assert.equal(size.minimum, 10);
  assert.equal(size.default, 250);
  assert.equal(size.maximum, undefined, 'no upper limit (APK B)');
  assert.deepEqual(size['x-emc2'], { field: 'wms-cache-size', unit: 'MB' });
  assert.equal(size.title, 'Cache size');
  assert.match(size.description, /plugin cache/, 'function 50: the tiles in the plugin cache');
  assert.doesNotMatch(size.description, /950|documents/, 'no bound but the setting (function 50)');
  const atOnce = wms.properties.requestsAtOnce;
  assert.equal(atOnce.title, 'Requests at a time');
  assert.deepEqual([atOnce.minimum, atOnce.maximum, atOnce.default], [1, 12, 8]);
  assert.match(wms.description, /as many at a time as set below/);
  assert.match(wms.description, /EPSG:3006, EPSG:4326 or EPSG:3857/, 'function 49: the CRSs');
  assert.deepEqual(wms.properties.crs.enum, ['EPSG:3006', 'EPSG:4326', 'EPSG:3857']);
  assert.match(atOnce.description, /a public server may ask for fewer/);
});

test('M10 function 30: an output link\'s empty address is this machine, and the hint says so', () => {
  const address = manifest.settings.properties.links.items.properties.address;
  assert.equal(address['x-emc2'].hint, 'Empty: this machine (127.0.0.1)');
  assert.match(address.description, /udp out: where to send; empty, 127\.0\.0\.1 at the port/);
});
