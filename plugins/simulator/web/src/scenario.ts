// Scenarios (brief function 32; T-143; A108 to A112): the Simulation workspace as one file of emcc's
// own versioned JSON. The browser builds it from the live picture and the server part's own part
// (`GET /scenario-state`), and imports it with ordinary change requests, from M11 in steps with up to
// 8 in flight (function 54), then the own part (`POST /scenario-state`, at most 1 MiB). Every id is
// new on import, and every reference to an object or layer of the file is remapped; a relation to an
// object not in the file is dropped.
import { changeRequests, uuidv7 } from '@emc2/plugin-sdk';
import type { ChangeOutcome, ChangeRequestContent, JsonValue, Layer, LayerContent, MapObject, MapObjectContent, Relation, Uuid } from '@emc2/plugin-sdk';
import { NO_CAMERAS, NOT_INSTALLED, reason, reportLines } from './cameras.ts';
import type { UavSimulationScenario } from './cameras.ts';
import { isMavlinkLayer, isVehicle, ROUTE_TYPE } from './picture.ts';
import { KIND_LABELS, kindOf, OFFERED_KINDS } from './sensors.ts';
import type { SimulatorServer } from './server.ts';

export const FORMAT = 'emcc-simulator-scenario';
/** From M11 every file is version 2, with or without `cameras` (function 55); a version 1 file imports as before. */
export const VERSION = 2;
/** The SDK's largest endpoint body (ADR-0041's documents are as large). */
export const MAX_STATE_BYTES = 1024 * 1024;

export interface ScenarioLayer extends LayerContent {
  readonly id: Uuid;
  readonly locked?: boolean;
}

export interface ScenarioObject extends MapObjectContent {
  readonly id: Uuid;
}

export interface ScenarioSensor {
  readonly platform: Uuid;
  readonly settings: { readonly [key: string]: JsonValue };
}

/** The simulator's own part: the chosen Ground truth outputs, and the sensors with every setting (A108). */
export interface ScenarioState {
  readonly outputs: readonly string[];
  readonly sensors: readonly ScenarioSensor[];
}

export interface Scenario {
  readonly format: typeof FORMAT;
  readonly version: number;
  readonly name: string;
  readonly exportedAt: string;
  readonly layers: readonly ScenarioLayer[];
  readonly objects: readonly ScenarioObject[];
  readonly simulator: ScenarioState;
  /** From version 2 (function 55): `uav-simulation`'s cameras part, as its service gives it; never read here. */
  readonly cameras?: unknown;
}

function isRecord(value: unknown): value is { readonly [key: string]: unknown } {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** A layer's or object's content: the store's version and meta are not part of a scenario. */
function content<T extends { readonly version: number; readonly meta: unknown }>(entity: T): Omit<T, 'version' | 'meta'> {
  return without(entity, ['version', 'meta']);
}

/** `value` without the members `keys`. */
function without<T extends object, K extends keyof T>(value: T, keys: readonly K[]): Omit<T, K> {
  return Object.fromEntries(Object.entries(value).filter(([k]) => !(keys as readonly string[]).includes(k))) as Omit<T, K>;
}

/**
 * The file from the live picture. From M11 (function 53, M11-S1) `mavlink`'s layers, every object in
 * them and its vehicles anywhere are left out: they are `mavlink`'s, not the scenario's. A sensor on a
 * vehicle keeps its platform's id (M11-S2).
 */
export function buildScenario(name: string, layers: readonly Layer[], objects: readonly MapObject[], state: ScenarioState, now: Date, cameras?: unknown): Scenario {
  const kept = layers.filter((l) => !isMavlinkLayer(l));
  const ids = new Set(kept.map((l) => l.id));
  return {
    format: FORMAT,
    version: VERSION,
    name,
    exportedAt: now.toISOString(),
    layers: kept.map((l) => content(l)),
    objects: objects.filter((o) => ids.has(o.layerId) && !isVehicle(o)).map((o) => content(o)),
    simulator: state,
    ...(cameras === undefined ? {} : { cameras }),
  };
}

/**
 * `<name>.emcc-simulation.json`, with characters a file name cannot hold replaced (A112). From M11 the
 * user sees "Simulation" for a scenario (owner, APS A); an older `.emcc-scenario.json` still imports.
 */
export function fileName(name: string): string {
  const safe = name.trim().replace(/[\\/:*?"<>|]+/g, '-');
  return `${safe === '' ? 'Simulation' : safe}.emcc-simulation.json`;
}

export function parseState(body: unknown): ScenarioState | null {
  if (!isRecord(body) || !Array.isArray(body['outputs']) || !Array.isArray(body['sensors'])) return null;
  const outputs = body['outputs'].filter((o): o is string => typeof o === 'string');
  const sensors = body['sensors'].flatMap((s): ScenarioSensor[] =>
    isRecord(s) && typeof s['platform'] === 'string' && isRecord(s['settings']) ? [{ platform: s['platform'], settings: s['settings'] as { readonly [key: string]: JsonValue } }] : [],
  );
  return { outputs, sensors };
}

/** The scenario in `text`, or why it cannot be imported; nothing is changed before this passes. */
export function readScenario(text: string): { readonly scenario: Scenario } | { readonly error: string } {
  let value: unknown;
  try {
    value = JSON.parse(text);
  } catch {
    return { error: 'The file is not JSON' };
  }
  if (!isRecord(value) || value['format'] !== FORMAT) return { error: 'The file is not an emcc simulation' };
  const version = value['version'];
  if (typeof version !== 'number') return { error: 'The simulation file has no version' };
  if (version > VERSION) return { error: `The simulation file is of version ${String(version)}, made by a newer emcc; this one reads up to version ${String(VERSION)}` };
  if (!Array.isArray(value['layers']) || !Array.isArray(value['objects'])) return { error: 'The simulation file has no layers or objects' };
  const state = parseState(value['simulator']);
  if (state === null) return { error: "The simulation file has no simulator part" };
  if (new TextEncoder().encode(JSON.stringify(state)).length > MAX_STATE_BYTES) {
    return { error: "The simulation file's simulator part is larger than 1 MiB, the most the server takes" };
  }
  const layers = value['layers'].filter((l): l is ScenarioLayer => isRecord(l) && typeof l['id'] === 'string' && typeof l['name'] === 'string');
  const objects = value['objects'].filter((o): o is ScenarioObject => isRecord(o) && typeof o['id'] === 'string' && typeof o['layerId'] === 'string');
  return {
    scenario: {
      format: FORMAT,
      version,
      name: typeof value['name'] === 'string' ? value['name'] : 'Simulation',
      exportedAt: typeof value['exportedAt'] === 'string' ? value['exportedAt'] : '',
      layers,
      objects,
      simulator: state,
      ...(value['cameras'] === undefined ? {} : { cameras: value['cameras'] }),
    },
  };
}

/** Replaces every string equal to an old id with its new id, everywhere in `value` (A111). */
function remapDeep(value: JsonValue, ids: ReadonlyMap<string, string>): JsonValue {
  if (typeof value === 'string') return ids.get(value) ?? value;
  if (Array.isArray(value)) return value.map((v: JsonValue) => remapDeep(v, ids));
  if (isRecord(value)) {
    const out: { [key: string]: JsonValue } = {};
    for (const [k, v] of Object.entries(value)) out[k] = remapDeep(v, ids);
    return out;
  }
  return value;
}

/**
 * The scenario with new ids (function 32): layers and objects get new UUIDs; each object's layer,
 * its simulator extension (a route's groups and events), its relations (others dropped) and the
 * sensors' platforms follow; a sensor whose platform is not in the file is dropped, unless that
 * platform is one of `vehicles`, the `mavlink` vehicles on this server, which keep their ids (M11-S2).
 */
export function remap(scenario: Scenario, newId: () => Uuid = uuidv7, vehicles: ReadonlySet<Uuid> = new Set()): Scenario {
  return remapWithIds(scenario, newId, vehicles).scenario;
}

/** {@link remap}, with the import's map of old to new ids for every layer and object of the file (function 55's `remap`). */
export function remapWithIds(scenario: Scenario, newId: () => Uuid = uuidv7, vehicles: ReadonlySet<Uuid> = new Set()): { readonly scenario: Scenario; readonly ids: Readonly<Record<string, string>> } {
  const ids = new Map<string, string>();
  for (const l of scenario.layers) ids.set(l.id, newId());
  for (const o of scenario.objects) ids.set(o.id, newId());
  const layers = scenario.layers.map((l) => ({ ...l, id: ids.get(l.id) ?? newId() }));
  const objects = scenario.objects.flatMap((o): ScenarioObject[] => {
    const layerId = ids.get(o.layerId);
    if (layerId === undefined) return [];
    const simulator = o.extensions?.['simulator'];
    const relations = (o.relations ?? []).flatMap((r: Relation): Relation[] => {
      const other = ids.get(r.objectId);
      return other === undefined ? [] : [{ kind: r.kind, objectId: other }];
    });
    return [{
      ...o,
      id: ids.get(o.id) ?? newId(),
      layerId,
      ...(o.extensions === undefined ? {} : { extensions: { ...o.extensions, ...(simulator === undefined ? {} : { simulator: remapDeep(simulator, ids) as { readonly [key: string]: JsonValue } }) } }),
      ...(o.relations === undefined ? {} : { relations }),
    }];
  });
  const sensors = scenario.simulator.sensors.flatMap((s): ScenarioSensor[] => {
    const platform = ids.get(s.platform) ?? (vehicles.has(s.platform) ? s.platform : undefined);
    return platform === undefined ? [] : [{ platform, settings: s.settings }];
  });
  return { scenario: { ...scenario, layers, objects, simulator: { outputs: scenario.simulator.outputs, sensors } }, ids: Object.fromEntries(ids) };
}

export type ImportMode = 'new' | 'merge';

/** What an import did: the store's refusals, each named (function 32: locked layers, labels). */
export interface ImportResult {
  readonly created: number;
  readonly deleted: number;
  readonly refusals: readonly string[];
  /**
   * What else the import did, beyond the refusals: the layers "As new" kept ("Layer <name> kept: it
   * holds a MAVLink vehicle", function 53) and the cameras added ("3 cameras added, stopped", function 55).
   */
  readonly notes: readonly string[];
  /** Why the import stopped, or null when it ran to its end. */
  readonly stopped: string | null;
}

export interface Changes {
  submit(request: ChangeRequestContent): Promise<ChangeOutcome>;
}

/** Submits one request and waits for it; the applied state, or null with the refusal listed. */
async function submit(changes: Changes, request: ChangeRequestContent, what: string, refusals: string[]): Promise<MapObject | Layer | null | false> {
  try {
    const outcome = await changes.submit(request);
    if (outcome.outcome === 'applied') return outcome.event.state;
    refusals.push(`${what}: ${outcome.rejection.message}`);
  } catch (e) {
    refusals.push(`${what}: ${e instanceof Error ? e.message : 'no answer'}`);
  }
  return false;
}

function layerContent(l: ScenarioLayer): LayerContent {
  return without(l, ['id', 'locked']);
}

function objectContent(o: ScenarioObject): MapObjectContent {
  return without(o, ['id']);
}

function objectName(o: { readonly properties?: { readonly name?: string } }): string {
  return o.properties?.name ?? 'an object';
}

/** What "As new" deletes, and the layers it keeps because they hold a `mavlink` vehicle (function 53, M11-S1). */
export interface Deletions {
  readonly objects: readonly MapObject[];
  readonly layers: readonly Layer[];
  readonly kept: readonly Layer[];
}

/**
 * "As new" deletes Simulation's objects and layers except `mavlink`'s: its layers, every object in
 * them and its vehicles anywhere stay, and so does a user's layer that holds a vehicle (function 53).
 */
export function asNewDeletions(current: { readonly layers: readonly Layer[]; readonly objects: readonly MapObject[] }): Deletions {
  const flown = new Set(current.layers.filter(isMavlinkLayer).map((l) => l.id));
  const ours = current.objects.filter((o) => !flown.has(o.layerId));
  const holding = new Set(ours.filter(isVehicle).map((o) => o.layerId));
  return {
    objects: ours.filter((o) => !isVehicle(o)),
    layers: current.layers.filter((l) => !flown.has(l.id) && !holding.has(l.id)),
    kept: current.layers.filter((l) => holding.has(l.id)),
  };
}

/** Up to this many change requests in flight within a step (function 54; M11-S6: a constant, not a setting). */
export const IN_FLIGHT = 8;

/** The import's steps, by the names the Import dialog shows (function 54). */
export type ImportStep = 'Deleting' | 'Layers' | 'Objects' | 'Routes' | 'Locks' | 'Simulator' | 'Cameras';

/** Where an import is: `done` of `total` requests, every request of the import counted, a refused one as done. */
export interface ImportProgress {
  readonly step: ImportStep;
  readonly done: number;
  readonly total: number;
}

/**
 * Runs `run` for every item, at most `limit` at a time: a place is reused as soon as its request is
 * answered. It ends when every item's request is answered or has failed. Nothing in a step depends
 * on another request of the same step (function 54).
 */
export async function inFlight<T>(items: readonly T[], run: (item: T) => Promise<void>, limit: number = IN_FLIGHT): Promise<void> {
  let next = 0;
  const lane = async (): Promise<void> => {
    while (next < items.length) {
      const item = items[next] as T;
      next++;
      await run(item);
    }
  };
  await Promise.all(Array.from({ length: Math.min(limit, items.length) }, lane));
}

/** The cameras' step (function 55): the service (null when `uav-simulation` is not there) and the import's id map. */
export interface CamerasStep {
  readonly service: UavSimulationScenario | null;
  readonly ids: Readonly<Record<string, string>>;
}

/**
 * Imports `scenario` (already remapped), in steps (function 54), each ending, every request answered
 * or failed, before the next begins: "As new" first deletes Simulation's objects, then its layers
 * (A110: the caller has reset the simulation and asked); then the layers are created unlocked, the
 * objects that are not routes, the routes (a route must find its tracks, function 9a), the locks
 * (the store refuses objects into a locked layer), the own part is posted, and last the cameras go to
 * `uav-simulation` when the file has them (function 55). "As new" starts from the file alone (owner,
 * ARA A): from a file without cameras it hands over an empty part, so the cameras there are removed
 * too. Within a step up to
 * `limit` requests are in flight. Each refusal is listed, and the import goes on with the rest.
 * `onProgress` hears each step's start and each answered request.
 */
export async function importScenario(
  changes: Changes,
  server: SimulatorServer,
  current: { readonly layers: readonly Layer[]; readonly objects: readonly MapObject[] },
  scenario: Scenario,
  mode: ImportMode,
  onProgress: (progress: ImportProgress) => void = () => undefined,
  limit: number = IN_FLIGHT,
  cameras: CamerasStep | null = null,
): Promise<ImportResult> {
  const refusals: string[] = [];
  let deleted = 0;
  let created = 0;
  const notes: string[] = [];
  const gone: Deletions = mode === 'new' ? asNewDeletions(current) : { objects: [], layers: [], kept: [] };
  for (const l of gone.kept) notes.push(`Layer ${l.name} kept: it holds a MAVLink vehicle`);
  // "As new" starts from the file alone (owner, ARA A, replacing M11-S4): a file without cameras
  // (version 1, or exported without them) hands over an empty part, so the cameras there are removed.
  // "Merge" from such a file leaves them and does not call the service.
  const emptied = scenario.cameras === undefined && mode === 'new';
  const part: unknown = emptied ? NO_CAMERAS : scenario.cameras;
  const service = part === undefined ? null : (cameras?.service ?? null);
  const others = scenario.objects.filter((o) => o.dataType !== ROUTE_TYPE);
  const routes = scenario.objects.filter((o) => o.dataType === ROUTE_TYPE);
  const locks = scenario.layers.filter((l) => l.locked === true);
  const total = gone.objects.length + gone.layers.length + scenario.layers.length + others.length + routes.length + locks.length + 1 + (service === null ? 0 : 1);
  let step: ImportStep = 'Deleting';
  let done = 0;
  const begin = (next: ImportStep): void => {
    step = next;
    onProgress({ step, done, total });
  };
  const answered = (): void => {
    done++;
    onProgress({ step, done, total });
  };

  if (mode === 'new') {
    begin('Deleting');
    await inFlight(gone.objects, async (o) => {
      if ((await submit(changes, changeRequests.deleteObject(o), `Delete ${objectName(o)}`, refusals)) !== false) deleted++;
      answered();
    }, limit);
    await inFlight(gone.layers, async (l) => {
      if ((await submit(changes, changeRequests.deleteLayer(l), `Delete the layer ${l.name}`, refusals)) !== false) deleted++;
      answered();
    }, limit);
  }
  begin('Layers');
  const made = new Map<Uuid, Layer | null>();
  await inFlight(scenario.layers, async (l) => {
    const state = await submit(changes, changeRequests.createLayer(l.id, layerContent(l)), `The layer ${l.name}`, refusals);
    if (state !== false) {
      made.set(l.id, state !== null && 'drawOrder' in state ? state : null);
      created++;
    }
    answered();
  }, limit);
  const create = async (o: ScenarioObject): Promise<void> => {
    // An object whose layer was refused is not sent; it counts as done, its layer's refusal listed.
    if (made.has(o.layerId) && (await submit(changes, changeRequests.createObject(o.id, objectContent(o)), objectName(o), refusals)) !== false) created++;
    answered();
  };
  begin('Objects');
  await inFlight(others, create, limit);
  begin('Routes');
  await inFlight(routes, create, limit);
  begin('Locks');
  await inFlight(locks, async (l) => {
    const layer = made.get(l.id);
    if (layer !== undefined && layer !== null) {
      await submit(changes, changeRequests.updateLayer(layer, { ...layerContent(l), locked: true }), `Lock the layer ${l.name}`, refusals);
    }
    answered();
  }, limit);
  begin('Simulator');
  // Function 36 (owner, PX; Q52 B): a sensor of a type not offered (in M6 a generic sensor) is left out and listed; its platform loads as usual.
  const sensors = scenario.simulator.sensors.filter((s) => {
    if (OFFERED_KINDS.includes(kindOf(s.settings))) return true;
    const platform = scenario.objects.find((o) => o.id === s.platform);
    refusals.push(`${platform?.properties?.name ?? KIND_LABELS[kindOf(s.settings)]}: generic sensors come later; not loaded`);
    return false;
  });
  const answer = await server.post('scenario-state', { mode, outputs: scenario.simulator.outputs, sensors });
  answered();
  // Without uav-simulation there are no cameras to remove, so an emptied part says nothing.
  if (part !== undefined && !emptied && service === null) refusals.push(`Cameras not imported: ${NOT_INSTALLED}`);
  if (service !== null) {
    begin('Cameras');
    try {
      const report = await service.importCameras(part, cameras?.ids ?? {}, mode === 'new' ? 'as-new' : 'merge');
      const lines = reportLines(report);
      refusals.push(...lines.problems);
      notes.push(...(emptied ? ['Cameras removed: the file has none'] : lines.notes));
    } catch (e) {
      refusals.push(`${emptied ? 'Cameras not removed' : 'Cameras not imported'}: ${reason(e)}`);
    }
    answered();
  }
  return { created, deleted, refusals, notes, stopped: answer.ok ? null : `The simulator's own part was not taken: ${answer.message}` };
}
