// The cameras as the panel shows them (brief functions 1, 2, 8 and 11): read from GET /cameras every
// 2 s while the panel is mounted (B5), and changed through the POST commands. The state is immutable;
// React reads it with useSyncExternalStore. M10's V1: the selected track for the panel's "New camera"
// (function 15) and the map's pickPoint for "Select on map" (function 16). V5: the cameras' file,
// exported and imported (function 19).
import { useSyncExternalStore } from 'react';
import { workspaceOf } from '@emc2/plugin-sdk';
import type { ChangeEvent, Layer, MapObject, MapView, Position, Unsubscribe, Uuid } from '@emc2/plugin-sdk';
import type { CamerasServer } from './server.ts';

/** The Simulation workspace, where the platforms are (brief function 3). */
export const SIMULATION_WORKSPACE = 'simulator.simulation';

/** Function 15: an object by id, also one the browser does not hold; null when it is not there or cannot be read. */
export type Lookup = (id: Uuid) => Promise<MapObject | null>;

/** Function 15: the one selected object, when it is a track of the simulation. */
export interface SelectedTrack {
  readonly id: Uuid;
  readonly name: string | null;
}

/** B5: how often the panel reads the cameras while it is mounted. */
export const READ_EVERY_MS = 2000;

export type Mode = 'trackPoint' | 'trackObject' | 'fixed' | 'sweep' | 'controlled';
export type CameraState = 'running' | 'stopped' | 'platformGone' | 'platformMissing' | 'targetGone' | 'outputMissing';

export const MODE_LABELS: Readonly<Record<Mode, string>> = {
  trackPoint: 'Track a point',
  trackObject: 'Track an object',
  fixed: 'Fixed angles',
  sweep: 'Sweep',
  controlled: 'Controlled',
};

/** M11, function 30: the row's mode, and for Controlled whether a command has come yet. */
export function modeLabel(c: CameraInfo): string {
  if (c.settings.mode === 'controlled' && !c.commanded) return 'Controlled (no commands yet)';
  return MODE_LABELS[c.settings.mode];
}

export const STATE_LABELS: Readonly<Record<CameraState, string>> = {
  running: 'Running',
  stopped: 'Stopped',
  platformGone: 'Platform gone',
  platformMissing: 'Platform missing',
  targetGone: 'Target gone',
  outputMissing: 'Output missing',
};

export const FRAME_SIZES = ['640x360', '1280x720', '1920x1080'] as const;

/** A camera's settings, as the server writes them (brief section 5). */
export interface Settings {
  readonly mode: Mode;
  readonly point: readonly [number, number] | null;
  readonly pointHeight: number;
  readonly target: Uuid | null;
  readonly azimuth: number;
  readonly depression: number;
  readonly sectorStart: number;
  readonly sectorEnd: number;
  readonly sweepRate: number;
  readonly horizontalFov: number;
  readonly frameSize: string;
  readonly frameRate: number;
  readonly height: number;
  readonly mission: string;
  /** The output channel's id, `plugin/link`, or null for none (function 9; C1). */
  readonly output: string | null;
  /** The micro sway (M9.2's V3; M10 plan point 8): on or off, and its values, kept while it is off. */
  readonly sway: boolean;
  readonly swayAmplitude: number;
  readonly swayMinFrequency: number;
  readonly swayMaxFrequency: number;
  readonly swayJoltsPerMinute: number;
  readonly swayJoltStrength: number;
  readonly swayJoltDecay: number;
  readonly swaySeed: number;
  /** `fmv` burns the camera's data into the video (CR-0055; M9.2's V2), off by default. */
  readonly overlay: boolean;
  /**
   * The poses carry the simulated tracks in view, which `fmv` draws as 3D models (brief function 24;
   * CR-0059 part 3 point 7), off by default and for a camera stored or exported before it.
   */
  readonly models: boolean;
  /**
   * How much `fmv` softens the models (brief function 25; AKT A): 0 Off, 1 Light, 2 Medium, 3 Strong; Light by default and
   * for a camera stored or exported before it; kept while the models are off.
   */
  readonly modelSoftness: number;
}

/** AKT A: the model softness's choices, by their values. */
export const SOFTNESS_LABELS: readonly string[] = ['Off', 'Light', 'Medium', 'Strong'];

export interface CameraInfo {
  readonly id: Uuid;
  /** Null for an imported camera whose platform was not found: "Platform missing" (function 19). */
  readonly platform: Uuid | null;
  readonly platformName: string | null;
  /** The platform's last reported `[longitude, latitude]`, or null while it is gone: Track a point's default point (section 5). */
  readonly platformPosition: readonly [number, number] | null;
  readonly targetName: string | null;
  readonly state: CameraState;
  readonly running: boolean;
  readonly settings: Settings;
  readonly poses: number;
  readonly targetGone: boolean;
  readonly output: string | null;
  /** The output's name: as offered now, else its last known name; null without an output, or when it was never seen. */
  readonly outputName: string | null;
  readonly outputMissing: boolean;
  readonly sent: number;
  /** Why the latest pose was not sent (C5, C6), or null. */
  readonly notSent: string | null;
  /** What the output link says back (function 9, part U); null without an output or while it is missing. */
  readonly outputState: LinkState | null;
  /** The link's detail for its state, e.g. "No destination"; may be empty; null as `outputState`. */
  readonly outputDetail: string | null;
  /** M11, function 30: a Controlled camera has had a command from the camera-control channel; false in the other modes. */
  readonly commanded: boolean;
}

/** An output link's state for its senders, as its plugin set it (part U, CR-0050). */
export type LinkState = 'ready' | 'degraded' | 'notSending';

/** An output on offer: a channel that takes `fmv.camera-pose` (function 9), and the camera that chose it (U10). */
export interface OutputInfo {
  readonly id: string;
  readonly name: string;
  readonly camera: Uuid | null;
  /** What the link says back (part U). */
  readonly state: LinkState;
  readonly detail: string;
}

/** A refused command: its message, the field the server named, if any, and the camera it was for (null for New camera). */
export interface Failure {
  readonly message: string;
  readonly field: string | null;
  readonly camera: Uuid | null;
}

export interface CamerasState {
  /** Null until the first answer. */
  readonly cameras: readonly CameraInfo[] | null;
  readonly outputs: readonly OutputInfo[];
  readonly readError: string | null;
  readonly failure: Failure | null;
  readonly busy: boolean;
  /** The camera whose form is open. */
  readonly open: Uuid | null;
  /** The map's selection, for "Use selection". */
  readonly selection: readonly Uuid[];
  /** Function 15: the selection when it is one track of the simulation, for the panel's "New camera". */
  readonly track: SelectedTrack | null;
  /** Function 16: whether there is a map view to pick a point on. */
  readonly canPick: boolean;
  /** Function 19: the last import's report, one line per camera, until it is closed. */
  readonly report: ImportReport | null;
}

/** Function 19: the report of an import. */
export interface ImportReport {
  readonly lines: readonly ImportLine[];
}

/** One imported camera: added, with what it misses (`platform`, `target`, `output`), and the server's line. */
export interface ImportLine {
  readonly camera: Uuid;
  readonly missing: readonly string[];
  readonly text: string;
}

/** Function 19: the download's name, and the largest file Import posts (the endpoint's 1 MiB). */
export const CAMERAS_FILE = 'uav-simulation-cameras.json';
export const MAX_FILE_BYTES = 1024 * 1024;

/** The name a camera is listed by: its platform's (brief function 11). */
export function cameraName(c: CameraInfo): string {
  return c.platformName ?? '(no name)';
}

export class CamerasModel {
  private readonly listeners = new Set<() => void>();
  private current: CamerasState = {
    cameras: null,
    outputs: [],
    readError: null,
    failure: null,
    busy: false,
    open: null,
    selection: [],
    track: null,
    canPick: false,
    report: null,
  };
  private watchers = 0;
  private timer: ReturnType<typeof setInterval> | null = null;
  private reading = false;
  private map: MapView | null = null;
  private simulationLayers = new Set<Uuid>();
  /** Counts the selection's checks, so only the latest one's answer is kept. */
  private checks = 0;

  constructor(
    private readonly server: CamerasServer,
    private readonly lookup: Lookup = () => Promise.resolve(null),
  ) {}

  readonly subscribe = (listener: () => void): Unsubscribe => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  readonly getState = (): CamerasState => this.current;

  private update(patch: Partial<CamerasState>): void {
    this.current = { ...this.current, ...patch };
    for (const listener of [...this.listeners]) listener();
  }

  /** For the panel's effect: reads at once and every 2 s while mounted; returns its cleanup. */
  readonly watch = (): (() => void) => {
    if (this.watchers++ === 0) {
      void this.read();
      this.timer = setInterval(() => void this.read(), READ_EVERY_MS);
    }
    let released = false;
    return () => {
      if (released) return;
      released = true;
      if (--this.watchers === 0 && this.timer !== null) {
        clearInterval(this.timer);
        this.timer = null;
      }
    };
  };

  async read(): Promise<void> {
    if (this.reading) return;
    this.reading = true;
    try {
      const answer = await this.server.get('cameras');
      if (!answer.ok) {
        this.update({ readError: answer.message });
        return;
      }
      this.update({ cameras: camerasOf(answer.body), outputs: outputsOf(answer.body), readError: null });
    } finally {
      this.reading = false;
    }
  }

  /** The map view: its selection for "Use selection" and "New camera", and its pickPoint for "Select on map". */
  setMap(map: MapView): void {
    this.map = map;
    this.update({ canPick: true });
    this.setSelection(map.selection.value);
    map.selection.onChange((ids) => {
      this.setSelection(ids);
    });
  }

  setSelection(ids: readonly Uuid[]): void {
    this.update({ selection: ids });
    void this.checkSelection();
  }

  /** Simulation's layers, from a live subscription without objects: a snapshot replaces them. */
  layersSnapshot(layers: readonly Layer[]): void {
    this.simulationLayers = new Set(layers.filter((l) => workspaceOf(l) === SIMULATION_WORKSPACE).map((l) => l.id));
    void this.checkSelection();
  }

  /** A batch of the same subscription: layers made, moved out of Simulation or deleted. */
  layerChanges(batch: readonly ChangeEvent[]): void {
    const next = new Set(this.simulationLayers);
    for (const e of batch) {
      if (e.entityType !== 'layer') continue;
      if (e.state !== null && workspaceOf(e.state as Layer) === SIMULATION_WORKSPACE) next.add(e.entityId);
      else next.delete(e.entityId);
    }
    this.simulationLayers = next;
    void this.checkSelection();
  }

  /** Function 15: whether the selection is one `core.symbol` in a Simulation layer. */
  private async checkSelection(): Promise<void> {
    const check = ++this.checks;
    const [id, ...more] = this.current.selection;
    if (id === undefined || more.length > 0) {
      if (this.current.track !== null) this.update({ track: null });
      return;
    }
    const object = await this.lookup(id).catch((): MapObject | null => null);
    if (check !== this.checks) return;
    const track = object !== null && object.type === 'core.symbol' && this.simulationLayers.has(object.layerId) ? { id, name: nameOf(object) } : null;
    this.update({ track });
  }

  /** Function 16: one click on the map, longitude first; null when cancelled (Escape, a right-click) or without a map view. */
  async pickPoint(signal: AbortSignal): Promise<Position | null> {
    if (this.map === null) return null;
    return this.map.pickPoint({ signal }).catch((): Position | null => null);
  }

  openCamera(id: Uuid | null): void {
    this.update({ open: id, failure: null });
  }

  dismissFailure(): void {
    this.update({ failure: null });
  }

  /** "New camera" on `platform`: a new camera, or the one already on it (U2), opened in the form. */
  async newCamera(platform: Uuid): Promise<boolean> {
    const answer = await this.command('cameras', { platform }, null, true);
    if (answer.ok) {
      const made = cameraOf(answer.body);
      if (made !== null) this.update({ open: made.id });
      return true;
    }
    if (answer.camera !== null) {
      this.update({ open: answer.camera, failure: null });
      return true;
    }
    return false;
  }

  /** Saves `patch` (settings, or `platform`) to camera `id`. */
  async save(id: Uuid, patch: Readonly<Record<string, unknown>>): Promise<boolean> {
    return (await this.command(`cameras/${id}`, patch, id)).ok;
  }

  async remove(id: Uuid): Promise<boolean> {
    const ok = (await this.command(`cameras/${id}/remove`, {}, id)).ok;
    if (ok && this.current.open === id) this.update({ open: null });
    return ok;
  }

  async start(id: Uuid): Promise<boolean> {
    return (await this.command(`cameras/${id}/start`, {}, id)).ok;
  }

  async stop(id: Uuid): Promise<boolean> {
    return (await this.command(`cameras/${id}/stop`, {}, id)).ok;
  }

  /** Function 19: the cameras' file as text, to save; null, with the failure at the panel's top, when the server refused it. */
  async exportCameras(): Promise<string | null> {
    this.update({ busy: true, failure: null, report: null });
    const answer = await this.server.get('cameras/export');
    this.update({ busy: false, failure: answer.ok ? null : { message: answer.message, field: null, camera: null } });
    return answer.ok ? JSON.stringify(answer.body, null, 2) : null;
  }

  /**
   * Function 19: reads a cameras' file in the browser and posts it. The server checks it whole; its
   * refusal shows at the panel's top, its report after an import. A file above 1 MiB, or one that is not
   * JSON, is refused here.
   */
  async importCameras(file: Blob): Promise<boolean> {
    if (this.current.busy) return false; // one import at a time: a second click would add the cameras twice
    this.update({ busy: true, failure: null, report: null });
    const refuse = (message: string): boolean => {
      this.update({ busy: false, failure: { message, field: null, camera: null } });
      return false;
    };
    if (file.size > MAX_FILE_BYTES) return refuse('The file is larger than 1 MiB; it is not a cameras file');
    let body: unknown;
    try {
      body = JSON.parse(await file.text()) as unknown;
    } catch {
      return refuse('The file is not JSON; it is not a cameras file');
    }
    const answer = await this.command('cameras/import', body, null);
    if (answer.ok) this.update({ report: { lines: linesOf(answer.body) } });
    return answer.ok;
  }

  closeReport(): void {
    this.update({ report: null });
  }

  /** `camera`: the camera the command is for. `opensCamera`: "New camera", whose 409 names the track's camera, which is opened instead (U2). */
  private async command(path: string, body: unknown, camera: Uuid | null, opensCamera = false) {
    this.update({ busy: true, failure: null });
    const answer = await this.server.post(path, body);
    const opens = !answer.ok && opensCamera && answer.camera !== null;
    this.update({ busy: false, failure: answer.ok || opens ? null : { message: answer.message, field: answer.field, camera } });
    await this.read();
    return answer;
  }
}

function linesOf(body: unknown): readonly ImportLine[] {
  if (typeof body !== 'object' || body === null) return [];
  const list = (body as { readonly report?: unknown }).report;
  return Array.isArray(list) ? list.filter((l): l is ImportLine => typeof l === 'object' && l !== null && typeof (l as { readonly text?: unknown }).text === 'string') : [];
}

function nameOf(object: MapObject): string | null {
  const name = object.properties?.name;
  return typeof name === 'string' && name !== '' ? name : null;
}

export function useCameras(model: CamerasModel): CamerasState {
  return useSyncExternalStore(model.subscribe, model.getState);
}

function outputsOf(body: unknown): readonly OutputInfo[] {
  if (typeof body !== 'object' || body === null) return [];
  const list = (body as { readonly outputs?: unknown }).outputs;
  return Array.isArray(list) ? list.filter((o): o is OutputInfo => typeof o === 'object' && o !== null && typeof (o as { readonly id?: unknown }).id === 'string') : [];
}

/** The mark after a link's name for its state (part U): none while it is ready. */
export function linkMark(state: LinkState | null): string {
  return state === 'notSending' ? ' (not sending)' : state === 'degraded' ? ' (degraded)' : '';
}

/** How a camera's output is shown: "No output" (C3), its name with what it says back, or its last known name marked missing (C4). */
export function outputLabel(c: CameraInfo): string {
  if (c.output === null) return 'No output';
  const name = c.outputName ?? c.output;
  return c.outputMissing ? `${name} (missing)` : `${name}${linkMark(c.outputState)}`;
}

/** The form's notice of what the output link says back: a warning, or for a ready link with a detail an info. */
export interface LinkNotice {
  readonly severity: 'info' | 'warning';
  readonly text: string;
}

/**
 * What the camera's output link says back, for the form's notice; null without an output, while it is
 * missing, and while it is ready without a detail. A ready link's detail is shown too (e.g. `fmv`'s
 * "WMS: unknown layer ortho_2024", its brief's function 33): the camera is sent and rendered, and the
 * link says what it lacks.
 */
export function linkNotice(c: CameraInfo): LinkNotice | null {
  const detail = c.outputDetail === null || c.outputDetail === '' ? '' : `: ${c.outputDetail}`;
  const has = detail !== '';
  if (c.outputState === 'notSending') return { severity: 'warning', text: `The output sends nothing${detail}` };
  if (c.outputState === 'degraded') return { severity: 'warning', text: `The output is degraded${detail}` };
  if (c.outputState === 'ready' && has) return { severity: 'info', text: `The output says${detail}` };
  return null;
}

function camerasOf(body: unknown): readonly CameraInfo[] {
  if (typeof body !== 'object' || body === null) return [];
  const list = (body as { readonly cameras?: unknown }).cameras;
  return Array.isArray(list) ? list.map(cameraOf).filter((c): c is CameraInfo => c !== null) : [];
}

/** The server's camera JSON; it is the plugin's own server part, so its shape is trusted once it is an object with an id. */
function cameraOf(value: unknown): CameraInfo | null {
  if (typeof value !== 'object' || value === null || typeof (value as { readonly id?: unknown }).id !== 'string') return null;
  return value as CameraInfo;
}
