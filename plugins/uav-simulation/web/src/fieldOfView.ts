// The cameras' fields of view on the map (brief function 18, M10's V4; ADR-0066 point 4, owner Q8 A):
// for each running camera its footprint and its line of sight, drawn by this web part as an overlay of
// its own (SDK 1.4.0's `area` and `line`), in Simulation only. Nothing is stored or sent: the overlay is
// not an object. The server part computes the points from each camera's latest pose, sway included, on
// flat ground at 0 m HAE (GET /footprints); a ray cut at 20 km is drawn dashed, so the footprint is
// plainly not a ground point there. The switch "Show fields of view" (on by default) is kept per user
// in this plugin's share of the setup. The look is the UXA's U1 (owner, 2026-11-24): a fixed violet on a
// white halo in every look and theme (docs/architecture/looks.md, "Fixed in every look and theme").
import { useSyncExternalStore } from 'react';
import type { CurrentWorkspace, JsonValue, MapView, Overlay, OverlayItem, Position, Setup, Style, Unsubscribe, Uuid } from '@emc2/plugin-sdk';
import { SIMULATION_WORKSPACE } from './cameras.ts';
import type { CamerasModel } from './cameras.ts';
import type { CamerasServer } from './server.ts';

/** Function 18: how often the fields of view are read while they are drawn. */
export const FOOTPRINTS_EVERY_MS = 500;

/** One camera's field of view, as GET /footprints gives it; every point `[longitude, latitude]`. */
export interface FootprintInfo {
  readonly camera: Uuid;
  readonly position: readonly [number, number];
  /** The picture's top left, top right, bottom right and bottom left. */
  readonly corners: readonly (readonly [number, number])[];
  readonly cut: readonly boolean[];
  readonly centre: readonly [number, number];
  readonly centreCut: boolean;
}

export interface FieldOfViewState {
  /** "Show fields of view". */
  readonly show: boolean;
  readonly footprints: readonly FootprintInfo[];
}

/** The setup share's key. */
const SHOW_KEY = 'showFieldsOfView';

// ---- The look (the UXA's U1; looks.md's fixed colours, never the look's accent) ----

/**
 * looks.md's violet for a simulated camera's field of view, the same in every look and theme: 5.9:1 on
 * its white halo, apart in hue from the affiliation fills, the selection's yellow and every accent.
 */
export const FIELD_OF_VIEW_VIOLET = '#9b00e8';

/** The white halo under each line, so the violet reads on light and dark maps alike. */
export const FIELD_OF_VIEW_HALO = '#ffffff';

const dash = (cut: boolean): NonNullable<Style['strokeDash']> => (cut ? 'dash' : 'solid');

/** The footprint's light fill, under its edges: violet at 15 %. */
export function fillStyle(): Style {
  return { fillColor: FIELD_OF_VIEW_VIOLET, fillOpacity: 0.15, strokeOpacity: 0 };
}

/** The white line under an edge, 4 px at 90 %; dashed with it. */
export function edgeHaloStyle(cut: boolean): Style {
  return { strokeColor: FIELD_OF_VIEW_HALO, strokeWidth: 4, strokeOpacity: 0.9, strokeDash: dash(cut) };
}

/** An edge of the footprint, 2 px violet: dashed where one of its corners was cut. */
export function edgeStyle(cut: boolean): Style {
  return { strokeColor: FIELD_OF_VIEW_VIOLET, strokeWidth: 2, strokeDash: dash(cut) };
}

/** The white line under the line of sight, 3 px at 90 %; dashed with it. */
export function sightHaloStyle(cut: boolean): Style {
  return { strokeColor: FIELD_OF_VIEW_HALO, strokeWidth: 3, strokeOpacity: 0.9, strokeDash: dash(cut) };
}

/** The line of sight, 1 px violet: dashed when it meets no ground within 20 km. */
export function sightStyle(cut: boolean): Style {
  return { strokeColor: FIELD_OF_VIEW_VIOLET, strokeWidth: 1, strokeDash: dash(cut) };
}

const at = (p: readonly [number, number]): Position => [p[0], p[1]];

/**
 * The overlay's items, bottom to top: every footprint's fill; every edge's halo, then every edge; every
 * line of sight's halo, then every line of sight. Each kind's halos come before all its lines, so where
 * two footprints overlap a halo never covers another camera's line.
 */
export function fieldOfViewItems(footprints: readonly FootprintInfo[]): OverlayItem[] {
  const fills: OverlayItem[] = [];
  const edgeHalos: OverlayItem[] = [];
  const edges: OverlayItem[] = [];
  const sightHalos: OverlayItem[] = [];
  const sights: OverlayItem[] = [];
  for (const f of footprints) {
    if (f.corners.length !== 4) continue;
    const ring = [...f.corners.map(at), at(f.corners[0] ?? f.centre)];
    fills.push({ kind: 'area', rings: [ring], style: fillStyle() });
    for (let i = 0; i < 4; i++) {
      const j = (i + 1) % 4;
      const positions = [ring[i] ?? at(f.centre), ring[j] ?? at(f.centre)];
      const cut = f.cut[i] === true || f.cut[j] === true;
      edgeHalos.push({ kind: 'line', positions, style: edgeHaloStyle(cut) });
      edges.push({ kind: 'line', positions, style: edgeStyle(cut) });
    }
    const sight = [at(f.position), at(f.centre)];
    sightHalos.push({ kind: 'line', positions: sight, style: sightHaloStyle(f.centreCut) });
    sights.push({ kind: 'line', positions: sight, style: sightStyle(f.centreCut) });
  }
  return [...fills, ...edgeHalos, ...edges, ...sightHalos, ...sights];
}

function isRecord(value: JsonValue): value is { readonly [key: string]: JsonValue } {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isFootprint(value: unknown): value is FootprintInfo {
  if (typeof value !== 'object' || value === null) return false;
  const f = value as Readonly<Record<string, unknown>>;
  return typeof f['camera'] === 'string' && Array.isArray(f['corners']) && Array.isArray(f['cut']) && Array.isArray(f['position']) && Array.isArray(f['centre']);
}

function footprintsOf(body: unknown): readonly FootprintInfo[] {
  if (typeof body !== 'object' || body === null) return [];
  const list = (body as { readonly footprints?: unknown }).footprints;
  return Array.isArray(list) ? list.filter(isFootprint) : [];
}

/**
 * The switch, and the overlay while it is on and Simulation is shown. Then it keeps the cameras read
 * (so it knows which run, also while the Cameras panel is closed) and, while one runs, reads GET
 * /footprints twice a second; otherwise it reads nothing and draws nothing.
 */
export class FieldOfViewModel {
  private readonly listeners = new Set<() => void>();
  private current: FieldOfViewState = { show: true, footprints: [] };
  private overlay: Overlay | null = null;
  private release: (() => void) | null = null;
  private timer: ReturnType<typeof setInterval> | null = null;
  private reading = false;
  private drawn: string | null = null;

  constructor(
    private readonly server: CamerasServer,
    private readonly cameras: CamerasModel,
    private readonly workspace: CurrentWorkspace,
    private readonly setup: Setup,
  ) {
    setup.register({
      save: (): JsonValue => ({ [SHOW_KEY]: this.current.show }),
      restore: (share) => {
        const show = isRecord(share) ? share[SHOW_KEY] : undefined;
        if (typeof show === 'boolean') this.setShow(show, false);
      },
    });
    cameras.subscribe(() => {
      this.follow();
    });
    workspace.onChange(() => {
      this.follow();
    });
  }

  readonly subscribe = (listener: () => void): Unsubscribe => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  readonly getState = (): FieldOfViewState => this.current;

  /** The map view to draw on; without one nothing is drawn. */
  setMap(map: MapView): void {
    this.overlay = map.createOverlay();
    this.follow();
  }

  /** "Show fields of view": kept in the setup share. */
  setShow(show: boolean, changed = true): void {
    if (show === this.current.show) return;
    this.update({ show });
    if (changed) this.setup.changed();
    this.follow();
  }

  private update(patch: Partial<FieldOfViewState>): void {
    this.current = { ...this.current, ...patch };
    for (const listener of [...this.listeners]) listener();
  }

  /** Starts or stops reading, after the switch, the workspace or the cameras changed. */
  private follow(): void {
    const shown = this.current.show && this.overlay !== null && this.workspace.current.id === SIMULATION_WORKSPACE;
    if (shown && this.release === null) this.release = this.cameras.watch();
    if (!shown && this.release !== null) {
      this.release();
      this.release = null;
    }
    const running = shown && (this.cameras.getState().cameras ?? []).some((c) => c.running);
    if (running && this.timer === null) {
      void this.read();
      this.timer = setInterval(() => void this.read(), FOOTPRINTS_EVERY_MS);
    }
    if (!running && this.timer !== null) {
      clearInterval(this.timer);
      this.timer = null;
    }
    if (!running && this.current.footprints.length > 0) this.update({ footprints: [] });
    this.draw();
  }

  private async read(): Promise<void> {
    if (this.reading) return;
    this.reading = true;
    try {
      const answer = await this.server.get('footprints');
      // A refused or failed read keeps what is drawn until the next one; the panel shows the cameras' own errors.
      if (answer.ok && this.timer !== null) {
        this.update({ footprints: footprintsOf(answer.body) });
        this.draw();
      }
    } finally {
      this.reading = false;
    }
  }

  private draw(): void {
    if (this.overlay === null) return;
    const shown = this.current.show && this.workspace.current.id === SIMULATION_WORKSPACE;
    const items = shown ? fieldOfViewItems(this.current.footprints) : [];
    if (items.length === 0) {
      if (this.drawn !== null) this.overlay.clear();
      this.drawn = null;
      return;
    }
    const key = JSON.stringify(items);
    if (key === this.drawn) return;
    this.drawn = key;
    this.overlay.set(items);
  }
}

export function useFieldOfView(model: FieldOfViewModel): FieldOfViewState {
  return useSyncExternalStore(model.subscribe, model.getState);
}
