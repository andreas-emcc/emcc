// M11's V2 (brief functions 31 to 33, U17): the web service `uav-simulation.scenario`, through which
// the simulator's scenario carries the cameras. Its interface is this plugin's own; the README documents
// it, and the simulator declares the same interface and key in its own code (plugins share no code).
import { serviceKey } from '@emc2/plugin-sdk';
import type { CamerasServer } from './server.ts';

/** One camera of a scenario's import: added (with its new id) or dropped, and what was missing. */
export interface CamerasImportLine {
  /** The new camera's id; for a dropped one, its place in the part, e.g. `#3`. */
  readonly camera: string;
  /** The platform's name. */
  readonly name: string;
  readonly outcome: 'added' | 'dropped';
  readonly missing?: readonly ('platform' | 'target' | 'output')[];
  /** Beyond the interface: the line as the panel's import report words it, e.g. "Owl 3: dropped (…)". */
  readonly text?: string;
}

export interface CamerasImportReport {
  readonly lines: readonly CamerasImportLine[];
}

export interface UavSimulationScenario {
  /** The cameras' part: today's cameras file (function 19), format version 1. */
  exportCameras(): Promise<unknown>;
  /** After the scenario's objects: the part back, with the scenario's old-to-new ids. */
  importCameras(part: unknown, remap: Readonly<Record<string, string>>, mode: 'as-new' | 'merge'): Promise<CamerasImportReport>;
}

export const SCENARIO = serviceKey<UavSimulationScenario>('uav-simulation.scenario', 'one');

/** Why a call was refused, as an `Error` the simulator names in its import's list (function 31). */
function refusal(what: string, status: number, message: string): Error {
  return new Error(status === 403 ? `${what}: they need the permission plugin.uav-simulation.edit` : `${what}: ${message}`);
}

/**
 * The service over the server part: the export through `GET /cameras/export`, the import through
 * `POST /cameras/scenario` (both `plugin.uav-simulation.edit`). `imported` is told after an import, so
 * the panel reads the cameras again.
 */
export function scenarioService(server: CamerasServer, imported: () => void): UavSimulationScenario {
  return {
    async exportCameras() {
      const answer = await server.get('cameras/export');
      if (!answer.ok) throw refusal('The cameras were not exported', answer.status, answer.message);
      return answer.body;
    },
    async importCameras(part, remap, mode) {
      const answer = await server.post('cameras/scenario', { part, remap, mode });
      if (!answer.ok) throw refusal('The cameras were not imported', answer.status, answer.message);
      imported();
      const lines = (answer.body as { readonly lines?: unknown } | null)?.lines;
      if (!Array.isArray(lines)) throw new Error('The cameras were imported, but the server sent no report');
      return { lines: lines as readonly CamerasImportLine[] };
    },
  };
}
