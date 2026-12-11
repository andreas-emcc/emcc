// The mission overlay (the brief, function 26; ADR-0069 point 8): each vehicle's uploaded mission as a
// line through its position items, numbered, the current item marked, drawn by this web part as an
// overlay of its own in Simulation only. It is not an object: nothing is stored or sent. A vehicle's
// mission is read (GET vehicles/{id}/mission) when GET vehicles says its version changed; the Vehicles
// panel reads GET vehicles once a second while it is shown and hands the rows here. The switch
// "Show missions on the map" (on by default) is kept per user in this plugin's share of the setup.
// The look: a magenta line on a white halo (the UXA's, looks.md, "Fixed in every look and theme"), so it
// reads on light and dark maps alike, apart from the affiliation fills, the selection's yellow and
// uav-simulation's violet. No tokens: the map does not follow the look.
import { useSyncExternalStore } from 'react';
import type { CurrentWorkspace, JsonValue, MapView, Overlay, OverlayItem, Position, Setup, Style, Unsubscribe } from '@emc2/plugin-sdk';
import type { LinkRow, VehiclesServer } from './vehicles.ts';

export const SIMULATION_WORKSPACE = 'simulator.simulation';

/** MAV_CMD: the items the line goes through (the brief, function 15); a point to look at is not on the way. */
const ON_THE_WAY = new Set([16, 17, 19, 21, 22]);

/** One item as GET vehicles/{id}/mission gives it. */
export interface MissionItem {
  readonly seq: number;
  readonly command: number;
  /** `[longitude, latitude]`, or null for an item without a point. */
  readonly position: readonly [number, number] | null;
}

/** One vehicle's mission, as last read. */
export interface VehicleMission {
  readonly vehicle: string;
  readonly version: number;
  readonly current: number | null;
  readonly items: readonly MissionItem[];
}

export interface MissionsState {
  /** "Show missions on the map". */
  readonly show: boolean;
}

/** The setup share's key. */
const SHOW_KEY = 'showMissions';

// ---- The look: a magenta line on a white halo (the UXA's, looks.md) ----

export const MISSION_LINE = '#b8007a';
export const MISSION_HALO = '#ffffff';
/** The current item's number: the same magenta, larger, on its halo. */
export const CURRENT_SIZE = 16;
export const NUMBER_SIZE = 12;

export function haloStyle(): Style {
  return { strokeColor: MISSION_HALO, strokeWidth: 4, strokeOpacity: 0.9 };
}

export function lineStyle(): Style {
  return { strokeColor: MISSION_LINE, strokeWidth: 2, strokeDash: 'dash', pointMarkers: 'circle' };
}

/**
 * The overlay's items, bottom to top: every mission's halo, then every line, then the numbers (an
 * item's sequence number + 1, as QGroundControl numbers them), the current one larger and marked.
 */
export function missionItems(missions: readonly VehicleMission[]): OverlayItem[] {
  const halos: OverlayItem[] = [];
  const lines: OverlayItem[] = [];
  const numbers: OverlayItem[] = [];
  for (const m of missions) {
    const points = m.items.filter((i) => i.position !== null && ON_THE_WAY.has(i.command));
    const positions: Position[] = points.map((i) => [i.position?.[0] ?? 0, i.position?.[1] ?? 0]);
    if (positions.length >= 2) {
      halos.push({ kind: 'line', positions, style: haloStyle() });
      lines.push({ kind: 'line', positions, style: lineStyle() });
    }
    points.forEach((i, k) => {
      const current = i.seq === m.current;
      numbers.push({
        kind: 'label',
        position: positions[k] ?? [0, 0],
        text: current ? `▶ ${String(i.seq + 1)}` : String(i.seq + 1),
        style: { color: MISSION_LINE, haloColor: MISSION_HALO, size: current ? CURRENT_SIZE : NUMBER_SIZE },
      });
    });
  }
  return [...halos, ...lines, ...numbers];
}

function isRecord(value: unknown): value is Readonly<Record<string, unknown>> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** A GET vehicles/{id}/mission answer, or null when it is not one. */
export function missionOf(body: unknown): VehicleMission | null {
  if (!isRecord(body) || typeof body['vehicle'] !== 'string' || typeof body['version'] !== 'number' || !Array.isArray(body['items'])) return null;
  const current = body['current'];
  const items = body['items'].flatMap((i: unknown): MissionItem[] => {
    if (!isRecord(i) || typeof i['seq'] !== 'number' || typeof i['command'] !== 'number') return [];
    const p = i['position'];
    const position = Array.isArray(p) && p.length === 2 && typeof p[0] === 'number' && typeof p[1] === 'number' ? ([p[0], p[1]] as const) : null;
    return [{ seq: i['seq'], command: i['command'], position }];
  });
  return { vehicle: body['vehicle'], version: body['version'], current: typeof current === 'number' ? current : null, items };
}

/**
 * The switch and the overlay. It keeps each vehicle's mission as last read, its current item from
 * the latest rows, and draws them while the switch is on and Simulation is shown.
 */
export class MissionsModel {
  private readonly listeners = new Set<() => void>();
  private state: MissionsState = { show: true };
  private overlay: Overlay | null = null;
  private readonly missions = new Map<string, VehicleMission>();
  /** The version each vehicle's mission is being read at. */
  private readonly reading = new Map<string, number>();
  private drawn: string | null = null;

  constructor(
    private readonly server: VehiclesServer,
    private readonly workspace: CurrentWorkspace,
    private readonly setup: Setup,
  ) {
    setup.register({
      save: (): JsonValue => ({ [SHOW_KEY]: this.state.show }),
      restore: (share) => {
        const show = isRecord(share) ? share[SHOW_KEY] : undefined;
        if (typeof show === 'boolean') this.setShow(show, false);
      },
    });
    workspace.onChange(() => {
      this.draw();
    });
  }

  readonly subscribe = (listener: () => void): Unsubscribe => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };

  readonly getState = (): MissionsState => this.state;

  /** The map view to draw on; without one nothing is drawn. */
  setMap(map: MapView): void {
    this.overlay = map.createOverlay();
    this.draw();
  }

  /** "Show missions on the map": kept in the setup share. */
  setShow(show: boolean, changed = true): void {
    if (show === this.state.show) return;
    this.state = { show };
    for (const listener of [...this.listeners]) listener();
    if (changed) this.setup.changed();
    this.draw();
  }

  /** The latest GET vehicles rows: a changed mission is read again, a gone one dropped, the current items followed. */
  update(links: readonly LinkRow[]): void {
    const seen = new Set<string>();
    for (const link of links) {
      for (const v of link.vehicles) {
        seen.add(v.id);
        const kept = this.missions.get(v.id);
        if (v.mission.count === 0) {
          this.missions.delete(v.id);
          continue;
        }
        if (kept !== undefined && kept.version === v.mission.version) {
          if (kept.current !== v.mission.current) this.missions.set(v.id, { ...kept, current: v.mission.current });
          continue;
        }
        if (this.reading.get(v.id) !== v.mission.version) void this.read(v.id, v.mission.version);
      }
    }
    for (const id of [...this.missions.keys()]) {
      if (!seen.has(id)) this.missions.delete(id); // its link stopped, or it left the settings
    }
    this.draw();
  }

  private async read(vehicle: string, version: number): Promise<void> {
    this.reading.set(vehicle, version);
    const answer = await this.server.get(`vehicles/${encodeURIComponent(vehicle)}/mission`);
    if (this.reading.get(vehicle) !== version) return; // a newer read is on its way
    this.reading.delete(vehicle);
    const mission = answer.ok ? missionOf(answer.body) : null;
    // A failed read draws nothing new; the next rows read it again.
    if (mission !== null) {
      if (mission.items.length === 0) this.missions.delete(vehicle);
      else this.missions.set(vehicle, mission);
      this.draw();
    }
  }

  private draw(): void {
    if (this.overlay === null) return;
    const shown = this.state.show && this.workspace.current.id === SIMULATION_WORKSPACE;
    const items = shown ? missionItems([...this.missions.values()]) : [];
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

export function useMissions(model: MissionsModel): MissionsState {
  return useSyncExternalStore(model.subscribe, model.getState);
}
