// Tests for tools/demo/demo-build.mjs: the scene objects' change request data, the layer references in
// settings, and that the shipped demo file and its scenes are well formed.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { objectData, pickOutput, remapScenario, resolveLayers, sceneObjects } from './demo-build.mjs';

const read = (file) => JSON.parse(readFileSync(new URL(file, import.meta.url), 'utf8'));

test('a unit, a line and an area become core.symbol and core.multipoint data in lon, lat order', () => {
  const unit = objectData({ kind: 'unit', sidc: '10031000161211040000', at: [18.4, 57.712], designation: '1 MECH', direction: 180 }, 'L');
  assert.deepEqual([unit.type, unit.layerId, unit.geometry], ['core.symbol', 'L', { type: 'Point', coordinates: [18.4, 57.712] }]);
  assert.deepEqual(unit.symbol.modifiers, { uniqueDesignation: '1 MECH', direction: 180 });
  const line = objectData({ kind: 'line', sidc: 'x', coordinates: [[1, 2], [3, 4]], name: 'Phase line' }, 'L');
  assert.deepEqual([line.type, line.geometry.type, line.properties.name], ['core.multipoint', 'LineString', 'Phase line']);
  const area = objectData({ kind: 'area', sidc: 'x', ring: [[1, 2], [3, 4], [5, 2]] }, 'L');
  assert.deepEqual(area.geometry.coordinates, [[[1, 2], [3, 4], [5, 2], [1, 2]]], 'the ring is closed');
  assert.throws(() => objectData({ kind: 'circle' }, 'L'));
});

test('the release scenario\'s symbols read as units', () => {
  assert.deepEqual(sceneObjects({ symbols: [{ sidc: 's', at: [18.02, 59.4], name: '1 INF' }] }), [{ kind: 'unit', sidc: 's', at: [18.02, 59.4], designation: '1 INF', direction: undefined }]);
});

test('"$layer:<name>" becomes the layer\'s id and name; an unknown layer is an error', () => {
  const layers = new Map([['Exercise – task force', 'id-1']]);
  assert.deepEqual(resolveLayers({ links: [{ sourceLayers: ['$layer:Exercise – task force'], name: 'tak' }] }, layers),
    { links: [{ sourceLayers: [{ id: 'id-1', name: 'Exercise – task force' }], name: 'tak' }] });
  assert.throws(() => resolveLayers('$layer:Nope', layers), /no layer named Nope/);
});

test('the demo file names only scenes that exist, every layer it refers to, and no secret', () => {
  const demo = read('./demo.json');
  const names = new Set();
  for (const file of demo.scenes) for (const layer of read(`./${file}`).layers) names.add(layer.name);
  const refs = JSON.stringify(demo.settings).match(/\$layer:[^"]+/g) ?? [];
  for (const ref of refs) assert.ok(names.has(ref.slice(7)), ref);
  assert.doesNotMatch(JSON.stringify([demo.settings, demo.documents]), /password|secret|BEGIN [A-Z ]*KEY/i);
});

test('every exercise object has a SIDC of 20 digits and positions on Gotland (lon 18, lat 57)', () => {
  for (const layer of read('./exercise.json').layers) {
    for (const o of layer.objects) {
      assert.match(o.sidc, /^\d{20}$/);
      const points = o.at ? [o.at] : o.coordinates ?? o.ring;
      for (const [lon, lat] of points) assert.ok(lon > 18 && lon < 19 && lat > 57 && lat < 58, `${o.designation ?? o.name}: ${lon}, ${lat}`);
    }
  }
});

test('a scenario gets new ids, and its layer, route, relations and sensor follow; a named layer keeps its id', () => {
  let n = 0;
  const file = {
    format: 'emcc-simulator-scenario', version: 1,
    layers: [{ id: 'L', name: 'Simulation' }],
    objects: [
      { id: 'P', layerId: 'L', relations: [{ kind: 'gmti.pairing', objectId: 'T' }, { kind: 'x', objectId: 'gone' }] },
      { id: 'T', layerId: 'L' },
      { id: 'R', layerId: 'L', dataType: 'simulator.route', extensions: { simulator: { groups: [['P']] }, other: { keep: 'P' } } },
      { id: 'X', layerId: 'nowhere' },
    ],
    simulator: { outputs: [], sensors: [{ platform: 'P', settings: {} }, { platform: 'gone', settings: {} }] },
  };
  const { scenario, ids } = remapScenario(file, () => `n${n++}`, (l) => (l.name === 'Simulation' ? 'kept' : undefined));
  assert.equal(ids.get('L'), 'kept');
  assert.deepEqual(scenario.objects.map((o) => o.layerId), ['kept', 'kept', 'kept'], 'an object of no layer in the file is left out');
  const [p, , r] = scenario.objects;
  assert.deepEqual(p.relations, [{ kind: 'gmti.pairing', objectId: ids.get('T') }]);
  assert.deepEqual(r.extensions, { simulator: { groups: [[ids.get('P')]] }, other: { keep: 'P' } }, 'only the simulator extension is remapped');
  assert.deepEqual(scenario.simulator.sensors, [{ platform: ids.get('P'), settings: {} }]);
  assert.throws(() => remapScenario({ ...file, format: 'other' }));
});

test('an output is picked by the one offered id that contains the text', () => {
  assert.equal(pickOutput([{ id: 'gmti/a' }, { id: 'gmti/b' }], 'gmti/b', 'r'), 'gmti/b');
  assert.equal(pickOutput(['fmv/out-1'], 'fmv/out-', 'c'), 'fmv/out-1');
  assert.throws(() => pickOutput([{ id: 'fmv/out-1' }, { id: 'fmv/out-2' }], 'fmv/out-', 'c'), /2 offered outputs/);
  assert.throws(() => pickOutput([], 'x', 'c'), /0 offered outputs/);
});

test('the demo scenario file is a simulator scenario whose camera platform, target and sensor are in it', () => {
  const demo = read('./demo.json');
  const file = read(`./${demo.simulation.scenario}`);
  const ids = new Set(file.objects.map((o) => o.id));
  for (const c of demo.simulation.cameras) { assert.ok(ids.has(c.platform)); if (c.target) assert.ok(ids.has(c.target)); }
  assert.equal(remapScenario(file).scenario.simulator.sensors.length, 1);
});
