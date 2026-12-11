// M11's N3 (brief function 55; uav-simulation's functions 31 to 33): the cameras in a scenario,
// through `uav-simulation`'s web service `uav-simulation.scenario`, in the manifest's `uses`. Its
// interface is `uav-simulation`'s (its README, "The interface: uav-simulation.scenario"), copied here
// as the simulator's own type: plugins share no code. Without `uav-simulation` the simulator works as
// before: `ctx.services.get` rejects at once.
import { serviceKey } from '@emc2/plugin-sdk';

/** One camera of a scenario's import: added (with its new id) or dropped, and what was missing. */
export interface CamerasImportLine {
  /** The new camera's id; for a dropped one, its place in the part, e.g. `#3`. */
  readonly camera: string;
  /** The platform's name. */
  readonly name: string;
  readonly outcome: 'added' | 'dropped';
  readonly missing?: readonly ('platform' | 'target' | 'output')[];
}

export interface CamerasImportReport {
  readonly lines: readonly CamerasImportLine[];
}

export interface UavSimulationScenario {
  /** The cameras' part: `uav-simulation`'s cameras file. The simulator never reads inside it. */
  exportCameras(): Promise<unknown>;
  /** After the scenario's objects: the part back, with the scenario's old-to-new ids. */
  importCameras(part: unknown, remap: Readonly<Record<string, string>>, mode: 'as-new' | 'merge'): Promise<CamerasImportReport>;
}

export const CAMERAS = serviceKey<UavSimulationScenario>('uav-simulation.scenario', 'one');

/**
 * A cameras part with no camera: `uav-simulation`'s cameras file (its function 19: `kind`,
 * `formatVersion` 1, `cameras`), which its scenario import takes empty (its function 33). "As new" from
 * a file without cameras hands it over, so `as-new` removes the cameras that were there (owner, ARA A).
 */
export const NO_CAMERAS = { kind: 'uav-simulation.cameras', formatVersion: 1, cameras: [] } as const;

/** Why there are no cameras when `uav-simulation` is not there (function 55). */
export const NOT_INSTALLED = 'uav-simulation is not installed';

/** The service, or the reason it is not there. */
export type CamerasService = () => Promise<UavSimulationScenario>;

/** An error's message, for the import's list and the export's note. */
export function reason(e: unknown): string {
  return e instanceof Error && e.message !== '' ? e.message : 'no answer';
}

/** The report's lines as the import's list words them (function 55): the dropped ones named, the added ones counted. */
export function reportLines(report: CamerasImportReport): { readonly problems: readonly string[]; readonly notes: readonly string[] } {
  const problems = report.lines
    .filter((l) => l.outcome === 'dropped')
    .map((l) => `Camera ${l.name}: dropped${l.missing === undefined || l.missing.length === 0 ? '' : `, ${l.missing.join(' and ')} missing`}`);
  const added = report.lines.filter((l) => l.outcome === 'added').length;
  return { problems, notes: added === 0 ? [] : [`${String(added)} camera${added === 1 ? '' : 's'} added, stopped`] };
}
