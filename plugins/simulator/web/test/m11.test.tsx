// M11 (brief functions 53 to 56): N1, `mavlink`'s vehicles in Simulation (criteria 82 to 84, the
// web part's side); N2, the import's steps, 8 requests at a time and its progress (criteria 87, 88);
// N3, the cameras in a scenario through uav-simulation's service (criteria 90, 91).
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ChangeOutcome, ChangeRequest, ChangeRequestContent, Layer, MapObject, Uuid } from '@emc2/plugin-sdk';
import { isMavlinkLayer, isVehicle, SIMULATION } from '../src/picture.ts';
import { CAMERAS } from '../src/cameras.ts';
import type { CamerasImportReport, UavSimulationScenario } from '../src/cameras.ts';
import { asNewDeletions, buildScenario, importScenario, IN_FLIGHT, readScenario, remap, remapWithIds } from '../src/scenario.ts';
import type { Changes, ImportProgress, ImportResult, Scenario } from '../src/scenario.ts';
import type { SimulatorServer } from '../src/server.ts';
import { activated, groups, layer, panel, route, ROUTE_A, routeInfo, SIM_LAYER, symbol, topBarItem, TRACK_1, TRACK_2, TRACK_3 } from './harness.tsx';
import type { Rig } from './harness.tsx';

const MAV_LAYER = '0192f000-0000-7000-8000-0000000000c1';
const VEHICLE_1 = '0192f000-0000-7000-8000-0000000000c2';
const VEHICLE_2 = '0192f000-0000-7000-8000-0000000000c3';
const AT = '2026-12-07T08:00:00.000Z';

/** A layer `mavlink` made in Simulation, as its link makes one. */
function mavlinkLayer(): Layer {
  return { ...layer(MAV_LAYER, SIMULATION), name: 'MAVLink sitl', meta: { created: { at: AT, by: { plugin: 'mavlink' } }, modified: { at: AT, by: { plugin: 'mavlink' } } } };
}

/** A vehicle as `mavlink` writes it: its declared field `vehicle` set. */
function vehicle(id: Uuid, layerId: Uuid, n: number): MapObject {
  return { ...symbol(id, layerId), properties: { name: `Copter ${String(n)}` }, extensions: { mavlink: { vehicle: `sitl/${String(n)}` } } };
}

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

describe('which objects are vehicles (criterion 82)', () => {
  it('a symbol with extensions.mavlink.vehicle is one, a mavlink.vehicle symbol without it is not; a layer mavlink made is a mavlink layer', () => {
    expect(isVehicle(vehicle(VEHICLE_1, MAV_LAYER, 1))).toBe(true);
    expect(isVehicle({ ...symbol(TRACK_1, SIM_LAYER), dataType: 'mavlink.vehicle' })).toBe(false);
    expect(isVehicle({ ...symbol(TRACK_1, SIM_LAYER), extensions: { mavlink: { vehicle: null } } })).toBe(false);
    expect(isMavlinkLayer(mavlinkLayer())).toBe(true);
    expect(isMavlinkLayer({ ...layer(SIM_LAYER, SIMULATION), meta: { created: { at: AT, by: { plugin: 'layer-panel' } }, modified: { at: AT, by: { plugin: 'layer-panel' } } } })).toBe(false);
  });
});

function feed(rig: Rig, objects: readonly MapObject[]): void {
  rig.ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION), mavlinkLayer()], objects });
  rig.ctx.setServerObjects(objects);
}

describe('"Put on route" leaves vehicles out (criterion 83)', () => {
  it('with two tracks and a vehicle chosen, offers the two and says 1 vehicle left out', async () => {
    const rig = await activated();
    feed(rig, [route(ROUTE_A, 'Alpha'), symbol(TRACK_2, SIM_LAYER), symbol(TRACK_3, SIM_LAYER), vehicle(VEHICLE_1, MAV_LAYER, 1)]);
    rig.server.on('POST', 'put-on-route', { status: 200, body: {} });
    await rig.ctx.runObjectAction('put-on-route', [TRACK_2, VEHICLE_1, TRACK_3]);
    const entry = rig.ctx.overlays.find((o) => o.id === 'put-on-route');
    if (entry === undefined) throw new Error('the dialog is not open');
    const Dialog = entry.component;
    render(<Dialog />);
    expect(screen.getByText(/2 objects chosen/)).toBeDefined();
    expect(screen.getByText('1 vehicle left out: flown by its MAVLink controller')).toBeDefined();
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Put on route' }));
      await Promise.resolve();
    });
    expect(rig.server.posts('put-on-route').map((c) => c.body)).toEqual([{ route: ROUTE_A, kind: 'single', objects: [TRACK_2, TRACK_3] }]);
  });

  it('the route editor lists a vehicle on a hand-written list as flown by MAVLink', async () => {
    const rig = await activated();
    feed(rig, [route(ROUTE_A, 'Alpha', { groups: groups(TRACK_1, VEHICLE_1) }), symbol(TRACK_1, SIM_LAYER), vehicle(VEHICLE_1, MAV_LAYER, 1)]);
    rig.server.on('GET', `routes/${ROUTE_A}`, { status: 200, body: routeInfo(ROUTE_A, 'Alpha', { version: 3, points: [], problems: [] }) });
    await rig.ctx.runObjectAction('edit-route', [ROUTE_A]);
    const Editor = panel(rig.ctx, 'route-editor');
    render(<Editor />);
    const list = await screen.findByRole('region', { name: 'Objects on the route' });
    expect(list.textContent).toContain('Copter 1 (flown by MAVLink)');
    expect(list.textContent).toContain('Track 1 (single)');
  });
});

// Criterion 84: a mavlink layer with two vehicles, a user's layer with three tracks, and a sensor on one vehicle.
const STATE = { outputs: [], sensors: [{ platform: VEHICLE_1, settings: { type: 'GROUND_RADAR', revisitSeconds: 10, outputs: [] } }] };

function picture(): { readonly layers: readonly Layer[]; readonly objects: readonly MapObject[] } {
  return {
    layers: [layer(SIM_LAYER, SIMULATION), mavlinkLayer()],
    objects: [symbol(TRACK_1, SIM_LAYER), symbol(TRACK_2, SIM_LAYER), symbol(TRACK_3, SIM_LAYER), vehicle(VEHICLE_1, MAV_LAYER, 1), vehicle(VEHICLE_2, MAV_LAYER, 2)],
  };
}

describe('scenarios and vehicles (criterion 84)', () => {
  it('the export has one layer and three objects, and the sensor with the vehicle\'s id', () => {
    const { layers, objects } = picture();
    const file = buildScenario('Exercise', layers, objects, STATE, new Date(AT));
    expect(file.layers.map((l) => l.id)).toEqual([SIM_LAYER]);
    expect(file.objects.map((o) => o.id)).toEqual([TRACK_1, TRACK_2, TRACK_3]);
    expect(file.simulator.sensors[0]?.platform).toBe(VEHICLE_1);
  });

  it('a vehicle a user moved into another layer is not exported, and "As new" keeps it and that layer, named', () => {
    const own = { ...layer(TRACK_3.replace(/3$/, 'e'), SIMULATION), name: 'Moved here' };
    const moved = vehicle(VEHICLE_2, own.id, 2);
    const current = { layers: [...picture().layers, own], objects: [...picture().objects.filter((o) => o.id !== VEHICLE_2), moved] };
    expect(buildScenario('X', current.layers, current.objects, STATE, new Date(AT)).objects.map((o) => o.id)).not.toContain(VEHICLE_2);
    const gone = asNewDeletions(current);
    expect(gone.objects.map((o) => o.id)).toEqual([TRACK_1, TRACK_2, TRACK_3]);
    expect(gone.layers.map((l) => l.id)).toEqual([SIM_LAYER]);
    expect(gone.kept.map((l) => l.name)).toEqual(['Moved here']);
  });

  it('the sensor keeps its vehicle on this server and is dropped on a store without it', () => {
    const { layers, objects } = picture();
    const file = buildScenario('Exercise', layers, objects, STATE, new Date(AT));
    expect(remap(file, undefined, new Set([VEHICLE_1, VEHICLE_2])).simulator.sensors.map((s) => s.platform)).toEqual([VEHICLE_1]);
    expect(remap(file).simulator.sensors).toEqual([]);
  });

  describe('"As new" in the browser', () => {
    let blobs: Blob[] = [];
    beforeEach(() => {
      blobs = [];
      URL.createObjectURL = vi.fn((b: Blob) => {
        blobs.push(b);
        return 'blob:scenario';
      });
      URL.revokeObjectURL = vi.fn();
      vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    });

    it('asks to delete 1 layer and 3 objects, keeps the mavlink layer and both vehicles, and the sensor on its vehicle', async () => {
      const rig = await activated();
      const { layers, objects } = picture();
      rig.ctx.live.snapshot({ layers, objects });
      rig.ctx.setServerObjects(objects);
      rig.server.on('GET', 'scenario-state', { status: 200, body: STATE });
      rig.server.on('POST', 'scenario-state', { status: 200, body: STATE });
      rig.server.on('POST', 'routes/reset', { status: 200, body: { running: false, routes: [] } });
      const Menu = topBarItem(rig.ctx, 'scenario');
      render(<Menu />);
      const file: Scenario = buildScenario('Exercise', layers, objects, STATE, new Date(AT));
      await act(async () => {
        fireEvent.change(screen.getByLabelText('Simulation file'), { target: { files: [new File([JSON.stringify(file)], 'Exercise.emcc-scenario.json')] } });
        await new Promise((r) => setTimeout(r, 0));
      });
      fireEvent.click(screen.getByRole('button', { name: 'Import' }));
      expect(screen.getByText('Delete 1 layer and 3 objects of Simulation?')).toBeDefined();
      act(() => {
        fireEvent.click(screen.getByRole('button', { name: 'Delete and import' }));
      });
      await waitFor(() => {
        expect(rig.server.posts('scenario-state')).toHaveLength(1);
      });
      const deleted = rig.ctx.submitted.filter((r: ChangeRequest) => r.operation === 'delete').map((r) => r.entityId);
      expect(deleted).toEqual([TRACK_1, TRACK_2, TRACK_3, SIM_LAYER]);
      const posted = rig.server.posts('scenario-state')[0]?.body as { readonly sensors: readonly { readonly platform: string }[] };
      expect(posted.sensors.map((s) => s.platform)).toEqual([VEHICLE_1]);
    });
  });
});

// ---------------------------------------------------------------- N2 (function 54)

const LOCKED_LAYER = '0192f000-0000-7000-8000-0000000000d1';

function id(n: number): Uuid {
  return `0192f000-0000-7000-8000-${n.toString(16).padStart(12, '0')}`;
}

/** A scenario of `count` objects: a tenth of them routes, a tenth in a locked layer. */
function scenarioOf(count: number): Scenario {
  const routes = Math.floor(count / 10);
  const inLocked = Math.floor(count / 10);
  const objects: MapObject[] = [];
  for (let n = 0; n < count - routes; n++) objects.push(symbol(id(0x100 + n), n < inLocked ? LOCKED_LAYER : SIM_LAYER));
  for (let n = 0; n < routes; n++) objects.push(route(id(0x900 + n), `Route ${String(n)}`));
  const layers = [layer(SIM_LAYER, SIMULATION), { ...layer(LOCKED_LAYER, SIMULATION), name: 'Locked', locked: true }];
  return buildScenario('Big', layers, objects, { outputs: [], sensors: [] }, new Date(AT));
}

/** The order the steps must keep: deletions of objects, of layers, then the layers, objects, routes and locks. */
function rank(r: ChangeRequestContent): number {
  if (r.operation === 'delete') return r.entityType === 'object' ? 0 : 1;
  if (r.operation === 'update') return 5;
  if (r.entityType === 'layer') return 2;
  return 'data' in r && r.data.dataType === 'simulator.route' ? 4 : 3;
}

/** A fake `Changes` that holds every answer until the test gives it. */
class Held implements Changes {
  readonly pending: { readonly request: ChangeRequestContent; readonly answer: (outcome: ChangeOutcome) => void }[] = [];
  readonly sent: ChangeRequestContent[] = [];
  /** Requests sent while one of another step was still unanswered. */
  readonly early: string[] = [];
  most = 0;

  submit(request: ChangeRequestContent): Promise<ChangeOutcome> {
    if (this.pending.some((p) => rank(p.request) !== rank(request))) this.early.push(`${request.operation} ${request.entityId}`);
    this.sent.push(request);
    return new Promise((answer) => {
      this.pending.push({ request, answer });
      this.most = Math.max(this.most, this.pending.length);
    });
  }
}

function applied(r: ChangeRequestContent): ChangeOutcome {
  const state = r.entityType === 'layer' && r.operation === 'create' && 'data' in r ? { ...r.data, id: r.entityId, version: 1, meta: { created: { at: AT, by: { plugin: 'simulator' } }, modified: { at: AT, by: { plugin: 'simulator' } } } } : null;
  return { outcome: 'applied', event: { state } } as unknown as ChangeOutcome;
}

function refused(r: ChangeRequestContent): ChangeOutcome {
  return { outcome: 'rejected', rejection: { requestId: id(1), entityType: r.entityType, operation: r.operation, entityId: r.entityId, code: 'VALIDATION_FAILED', message: 'Refused by the test', at: AT } } as unknown as ChangeOutcome;
}

/** A create request's object name, if any. */
function nameOf(r: ChangeRequestContent): string | undefined {
  return (r as { readonly data?: { readonly properties?: { readonly name?: string } } }).data?.properties?.name;
}

const SERVER = { post: () => Promise.resolve({ ok: true, status: 200, body: {} }) } as unknown as SimulatorServer;

async function flush(): Promise<void> {
  for (let i = 0; i < 10; i++) await Promise.resolve();
}

/** Answers the held requests, one at a time and out of order, until the import ends. */
async function drain(held: Held, running: Promise<ImportResult>): Promise<ImportResult> {
  const state = { ended: false };
  void running.then(() => {
    state.ended = true;
  });
  for (let k = 0; !state.ended; k++) {
    await flush();
    const [next] = held.pending.splice(k % Math.max(held.pending.length, 1), 1);
    if (next !== undefined) next.answer(applied(next.request));
  }
  return running;
}

describe('the import in steps, 8 at a time (criterion 87)', () => {
  const current = { layers: [layer(SIM_LAYER, SIMULATION)], objects: [1, 2, 3, 4, 5].map((n) => symbol(id(n), SIM_LAYER)) };

  it('never more than 8 unanswered, no step before the last one is answered, routes after the objects, locks last', async () => {
    const held = new Held();
    const result = await drain(held, importScenario(held, SERVER, current, scenarioOf(100), 'new'));
    expect(IN_FLIGHT).toBe(8);
    expect(held.most).toBe(8);
    expect(held.early).toEqual([]);
    const ranks = held.sent.map(rank);
    expect(ranks).toEqual([...ranks].sort((a, b) => a - b));
    expect(ranks.filter((r) => r === 5)).toHaveLength(1); // the one locked layer
    expect(result).toMatchObject({ created: 102, deleted: 6, refusals: [] });
  });

  it('ends with the same requests as one at a time', async () => {
    const one = new Held();
    await drain(one, importScenario(one, SERVER, current, scenarioOf(100), 'new', undefined, 1));
    expect(one.most).toBe(1);
    const eight = new Held();
    await drain(eight, importScenario(eight, SERVER, current, scenarioOf(100), 'new'));
    const key = (r: ChangeRequestContent) => JSON.stringify(r);
    expect(eight.sent.map(key).sort()).toEqual(one.sent.map(key).sort());
  });

  it('counts from 0 to N, every request, and names each step', async () => {
    const held = new Held();
    const seen: ImportProgress[] = [];
    await drain(held, importScenario(held, SERVER, current, scenarioOf(20), 'new', (p) => seen.push(p)));
    const total = 5 + 1 + 2 + 20 + 1 + 1; // deletions, layers, objects, the lock, the simulator's part
    expect(seen[0]).toEqual({ step: 'Deleting', done: 0, total });
    expect(seen.at(-1)).toEqual({ step: 'Simulator', done: total, total });
    expect([...new Set(seen.map((p) => p.step))]).toEqual(['Deleting', 'Layers', 'Objects', 'Routes', 'Locks', 'Simulator']);
    expect(seen.map((p) => p.done)).toEqual([...seen.map((p) => p.done)].sort((a, b) => a - b));
  });
});

describe('the Import dialog\'s progress (criterion 88)', () => {
  beforeEach(() => {
    URL.createObjectURL = vi.fn(() => 'blob:scenario');
    URL.revokeObjectURL = vi.fn();
  });

  it('shows n of N and the step, greys Import and its own Close while it runs, lists a refusal and ends with Done', async () => {
    const rig = await activated();
    const objects = [1, 2, 3, 4, 5].map((n) => symbol(id(n), SIM_LAYER));
    rig.ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)], objects });
    rig.ctx.setServerObjects(objects);
    rig.server.on('POST', 'scenario-state', { status: 200, body: { outputs: [], sensors: [] } });
    rig.server.on('POST', 'routes/reset', { status: 200, body: { running: false, routes: [] } });
    const held = new Held();
    vi.spyOn(rig.ctx.changes, 'submit').mockImplementation((r) => held.submit(r));
    const Menu = topBarItem(rig.ctx, 'scenario');
    render(<Menu />);
    const file = scenarioOf(20);
    await act(async () => {
      fireEvent.change(screen.getByLabelText('Simulation file'), { target: { files: [new File([JSON.stringify(file)], 'Big.emcc-scenario.json')] } });
      await new Promise((r) => setTimeout(r, 0));
    });
    fireEvent.click(screen.getByRole('button', { name: 'Import' }));
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Delete and import' }));
      await flush();
    });
    const dialog = await screen.findByRole('dialog', { name: 'Import Big' });
    const total = 5 + 1 + 2 + 20 + 1 + 1;
    const texts: string[] = [];
    const bar = () => dialog.querySelector('progress');
    expect(bar()?.getAttribute('max')).toBe(String(total));
    expect(screen.getByRole('button', { name: 'Close' }).hasAttribute('disabled')).toBe(true);
    fireEvent.click(screen.getByRole('button', { name: 'Simulation' }));
    expect(screen.getByRole('menuitem', { name: 'Import simulation…' }).getAttribute('aria-disabled') ?? String(screen.getByRole('menuitem', { name: 'Import simulation…' }).hasAttribute('disabled'))).toBe('true');
    expect(screen.getByText('An import is running')).toBeDefined();
    fireEvent.click(screen.getByRole('button', { name: 'Simulation' }));
    while (dialog.querySelector('progress') !== null) {
      const text = dialog.querySelector('p')?.textContent ?? '';
      if (text !== '' && texts.at(-1) !== text) texts.push(text);
      const next = held.pending.shift();
      await act(async () => {
        if (next !== undefined) next.answer(nameOf(next.request) === 'Route 1' ? refused(next.request) : applied(next.request));
        await flush();
      });
    }
    expect(texts[0]).toBe(`Deleting: 0 of ${String(total)}`);
    expect(texts.some((t) => t.startsWith('Objects: '))).toBe(true);
    expect(texts.some((t) => t.startsWith('Routes: '))).toBe(true);
    expect(texts.some((t) => t.startsWith('Locks: '))).toBe(true);
    expect(within(dialog).getByText('Done: 21 created, 6 deleted')).toBeDefined();
    expect(within(dialog).getByRole('list', { name: 'Refused' }).textContent).toContain('Refused by the test');
    expect(screen.getByRole('button', { name: 'Close' }).hasAttribute('disabled')).toBe(false);
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('dialog', { name: 'Import Big' })).toBeNull();
  });
});

// ---------------------------------------------------------------- N3 (function 55)

/** uav-simulation's cameras part, as its service gives it; the simulator never reads inside it. */
const PART = { format: 'emcc-uav-cameras', version: 1, cameras: [{ platform: TRACK_1, target: TRACK_2 }] };

interface CameraCall {
  readonly part: unknown;
  readonly remap: Readonly<Record<string, string>>;
  readonly mode: string;
}

function fakeCameras(options: { readonly report?: CamerasImportReport; readonly exportFails?: string; readonly importFails?: string } = {}): { readonly calls: CameraCall[]; readonly service: UavSimulationScenario } {
  const calls: CameraCall[] = [];
  return {
    calls,
    service: {
      exportCameras: () => (options.exportFails === undefined ? Promise.resolve(PART) : Promise.reject(new Error(options.exportFails))),
      importCameras: (part, map, mode) => {
        calls.push({ part, remap: map, mode });
        return options.importFails === undefined ? Promise.resolve(options.report ?? { lines: [] }) : Promise.reject(new Error(options.importFails));
      },
    },
  };
}

const AT_ONCE: Changes = { submit: (r) => Promise.resolve(applied(r)) };

function cameraScenario(cameras?: unknown): Scenario {
  return buildScenario('Cams', [layer(SIM_LAYER, SIMULATION)], [symbol(TRACK_1, SIM_LAYER), symbol(TRACK_2, SIM_LAYER), route(ROUTE_A, 'Alpha')], { outputs: [], sensors: [] }, new Date(AT), cameras);
}

describe('the cameras\' export (criterion 90)', () => {
  let blobs: Blob[] = [];
  beforeEach(() => {
    blobs = [];
    URL.createObjectURL = vi.fn((b: Blob) => {
      blobs.push(b);
      return 'blob:scenario';
    });
    URL.revokeObjectURL = vi.fn();
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
  });

  async function exported(service: UavSimulationScenario | null): Promise<Scenario> {
    const rig = await activated();
    if (service !== null) rig.ctx.provideAs(CAMERAS, service);
    rig.ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)], objects: [symbol(TRACK_1, SIM_LAYER)] });
    rig.server.on('GET', 'scenario-state', { status: 200, body: { outputs: [], sensors: [] } });
    const Menu = topBarItem(rig.ctx, 'scenario');
    render(<Menu />);
    fireEvent.click(screen.getByRole('button', { name: 'Simulation' }));
    fireEvent.click(await screen.findByRole('menuitem', { name: 'Export simulation…' }));
    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Export' }));
      await flush();
      await new Promise((r) => setTimeout(r, 0));
    });
    return JSON.parse(await (blobs[0] ?? new Blob()).text()) as Scenario;
  }

  it('with the service, the file has version 2 and cameras equal to the part it gave', async () => {
    const file = await exported(fakeCameras().service);
    expect(file.version).toBe(2);
    expect(file.cameras).toEqual(PART);
    expect(screen.queryByText(/Exported without cameras/)).toBeNull();
  });

  it('with an exportCameras that rejects, the file has no cameras and the export names the reason', async () => {
    const reason = 'The cameras were not exported: they need the permission plugin.uav-simulation.edit';
    const file = await exported(fakeCameras({ exportFails: reason }).service);
    expect(file.version).toBe(2);
    expect(file).not.toHaveProperty('cameras');
    expect(await screen.findByText(`Exported without cameras: ${reason}`)).toBeDefined();
  });
});

describe('the cameras\' import (criterion 91)', () => {
  it('hands the service the file\'s cameras, every layer\'s and object\'s old and new id, and the mode; its report joins the list', async () => {
    const fake = fakeCameras({ report: { lines: [
      { camera: 'c-1', name: 'Track 1', outcome: 'added' },
      { camera: 'c-2', name: 'Track 2', outcome: 'added' },
      { camera: '#3', name: 'Hawk', outcome: 'dropped', missing: ['platform'] },
    ] } });
    const file = cameraScenario(PART);
    const { scenario, ids } = remapWithIds(file);
    const result = await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'new', undefined, IN_FLIGHT, { service: fake.service, ids });
    expect(fake.calls).toHaveLength(1);
    expect(fake.calls[0]?.part).toEqual(PART);
    expect(fake.calls[0]?.mode).toBe('as-new');
    expect(Object.keys(fake.calls[0]?.remap ?? {}).sort()).toEqual([SIM_LAYER, TRACK_1, TRACK_2, ROUTE_A].sort());
    expect(Object.values(fake.calls[0]?.remap ?? {}).sort()).toEqual([...scenario.layers.map((l) => l.id), ...scenario.objects.map((o) => o.id)].sort());
    expect(result.refusals).toEqual(['Camera Hawk: dropped, platform missing']);
    expect(result.notes).toEqual(['2 cameras added, stopped']);
    await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'merge', undefined, IN_FLIGHT, { service: fake.service, ids });
    expect(fake.calls[1]?.mode).toBe('merge');
  });

  it('counts the cameras\' request and names its step', async () => {
    const fake = fakeCameras();
    const { scenario, ids } = remapWithIds(cameraScenario(PART));
    const seen: ImportProgress[] = [];
    await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'merge', (p) => seen.push(p), IN_FLIGHT, { service: fake.service, ids });
    expect(seen.at(-1)).toEqual({ step: 'Cameras', done: 6, total: 6 });
  });

  it('"As new" from a version 1 file and from a version 2 file without cameras removes the cameras there: an empty part, as-new (owner, ARA A)', async () => {
    const fake = fakeCameras();
    const v1 = readScenario(JSON.stringify({ ...cameraScenario(), version: 1 }));
    if ('error' in v1) throw new Error(v1.error);
    expect(v1.scenario).not.toHaveProperty('cameras');
    for (const file of [v1.scenario, cameraScenario()]) {
      const { scenario, ids } = remapWithIds(file);
      const seen: ImportProgress[] = [];
      const result = await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'new', (p) => seen.push(p), IN_FLIGHT, { service: fake.service, ids });
      expect(result.refusals).toEqual([]);
      expect(result.notes).toEqual(['Cameras removed: the file has none']);
      expect(seen.at(-1)).toEqual({ step: 'Cameras', done: 6, total: 6 });
    }
    expect(fake.calls).toHaveLength(2);
    for (const call of fake.calls) {
      expect(call.part).toEqual({ kind: 'uav-simulation.cameras', formatVersion: 1, cameras: [] });
      expect(call.mode).toBe('as-new');
    }
  });

  it('"Merge" from a file without cameras does not call it; without uav-simulation "As new" lists nothing about cameras; a refused removal is listed', async () => {
    const fake = fakeCameras();
    const { scenario, ids } = remapWithIds(cameraScenario());
    const merged = await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'merge', undefined, IN_FLIGHT, { service: fake.service, ids });
    expect(merged.refusals).toEqual([]);
    expect(fake.calls).toEqual([]);
    const without = await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'new', undefined, IN_FLIGHT, { service: null, ids });
    expect(without.refusals).toEqual([]);
    expect(without.notes).toEqual([]);
    const refused = await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'new', undefined, IN_FLIGHT, { service: fakeCameras({ importFails: 'The cameras were not imported: they need the permission plugin.uav-simulation.edit' }).service, ids });
    expect(refused.refusals).toEqual(['Cameras not removed: The cameras were not imported: they need the permission plugin.uav-simulation.edit']);
  });

  it('without the service the list says the cameras were not imported; a rejection is listed and the import still ends', async () => {
    const { scenario, ids } = remapWithIds(cameraScenario(PART));
    const without = await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'new', undefined, IN_FLIGHT, { service: null, ids });
    expect(without.refusals).toEqual(['Cameras not imported: uav-simulation is not installed']);
    const refused = await importScenario(AT_ONCE, SERVER, { layers: [], objects: [] }, scenario, 'new', undefined, IN_FLIGHT, { service: fakeCameras({ importFails: 'The cameras were not imported: format version 9' }).service, ids });
    expect(refused.refusals).toEqual(['Cameras not imported: The cameras were not imported: format version 9']);
    expect(refused.created).toBe(4);
  });

  it('in the menu, "As new" from an old .emcc-scenario.json asks the service to remove the cameras (the ITA T1 finding; owner, ARA A)', async () => {
    const rig = await activated();
    const fake = fakeCameras();
    rig.ctx.provideAs(CAMERAS, fake.service);
    const objects = [symbol(TRACK_1, SIM_LAYER)];
    rig.ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)], objects });
    rig.ctx.setServerObjects(objects);
    rig.server.on('POST', 'scenario-state', { status: 200, body: { outputs: [], sensors: [] } });
    rig.server.on('POST', 'routes/reset', { status: 200, body: { running: false, routes: [] } });
    const Menu = topBarItem(rig.ctx, 'scenario');
    render(<Menu />);
    const old = { ...cameraScenario(), version: 1 };
    await act(async () => {
      fireEvent.change(screen.getByLabelText('Simulation file'), { target: { files: [new File([JSON.stringify(old)], 'Old.emcc-scenario.json')] } });
      await new Promise((r) => setTimeout(r, 0));
    });
    fireEvent.click(screen.getByRole('button', { name: 'Import' }));
    act(() => {
      fireEvent.click(screen.getByRole('button', { name: 'Delete and import' }));
    });
    const dialog = await screen.findByRole('dialog', { name: 'Import Cams' });
    await waitFor(() => {
      expect(within(dialog).getByText(/^Done:/)).toBeDefined();
    });
    expect(fake.calls.map((c) => [c.part, c.mode])).toEqual([[{ kind: 'uav-simulation.cameras', formatVersion: 1, cameras: [] }, 'as-new']]);
    expect(within(dialog).getByText('Cameras removed: the file has none')).toBeDefined();
  });

  it('a version 3 file is refused whole', () => {
    expect(readScenario(JSON.stringify({ ...cameraScenario(PART), version: 3 }))).toEqual({ error: 'The simulation file is of version 3, made by a newer emcc; this one reads up to version 2' });
  });
});
