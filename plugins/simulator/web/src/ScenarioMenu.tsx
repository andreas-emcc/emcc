// The Scenario button in the top bar (brief function 48, T-152; SDK 1.6.0 part F), shown in
// Simulation only: its menu's "Export scenario…" and "Import scenario…" do what function 32's two
// buttons in the Routes panel did (A110, A112), which they replace. The export needs
// `plugin.simulator.view`; the import `plugin.simulator.edit` and `plugin.simulator.run`, and works
// only while the simulation is reset or paused. "As new" asks before it deletes anything. From M11
// the Import dialog stays open while the import runs and shows its progress (function 54), and every
// text a user sees says "Simulation" for a scenario (owner, APS A): "Simulation", "Export simulation…",
// `<name>.emcc-simulation.json`. The internal names (this file, `scenario-state`, the format id) stay.
import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { Clapperboard, Download, Upload } from 'lucide-react';
import { Button, ConfirmDialog, Menu, Notice, Popover, Select, TextField } from '@emc2/plugin-sdk';
import type { MenuItem } from '@emc2/plugin-sdk';
import { NOT_INSTALLED, reason } from './cameras.ts';
import type { CamerasService, UavSimulationScenario } from './cameras.ts';
import { useModel } from './model.ts';
import { isVehicle } from './picture.ts';
import type { SimulationPicture } from './picture.ts';
import type { Rights } from './permissions.ts';
import type { RoutesModel } from './routes.ts';
import { asNewDeletions, buildScenario, fileName, importScenario, IN_FLIGHT, parseState, readScenario, remapWithIds } from './scenario.ts';
import type { Changes, ImportMode, ImportProgress, ImportResult, Scenario } from './scenario.ts';
import type { SimulatorServer } from './server.ts';

/** The top-bar item's id and place (function 48): after the bookmarks (order 0). */
export const SCENARIO_ITEM = 'scenario';
export const SCENARIO_ORDER = 20;

export const IMPORT_HINT = 'Importing a simulation needs the rights to change and to run it';
export const RUNNING_HINT = 'Pause or reset the simulation before importing one';
/** Import greyed while an import runs (function 54, M11-S3: in one browser). */
export const IMPORT_RUNNING = 'An import is running';

/** "1 layer", "2 layers". */
export function count(n: number, word: string): string {
  return `${String(n)} ${word}${n === 1 ? '' : 's'}`;
}

/** Saves `text` as a file in the browser's downloads. */
export function download(name: string, text: string): void {
  const url = URL.createObjectURL(new Blob([text], { type: 'application/json' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  link.click();
  URL.revokeObjectURL(url);
}

export function ScenarioMenu(props: {
  readonly server: SimulatorServer;
  readonly picture: SimulationPicture;
  readonly changes: Changes;
  /** Whether the simulation runs: read while the menu is open. */
  readonly routes: RoutesModel;
  readonly rights: Rights;
  /** `uav-simulation`'s scenario service (function 55); rejects at once when it is not there. */
  readonly cameras: CamerasService;
}) {
  const { server, picture, routes } = props;
  const anchor = useRef<HTMLSpanElement>(null);
  const file = useRef<HTMLInputElement>(null);
  const [open, setOpen] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [name, setName] = useState('Simulation');
  const [loaded, setLoaded] = useState<Scenario | null>(null);
  const [mode, setMode] = useState<ImportMode>('new');
  const [confirming, setConfirming] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  /** The import in its dialog (function 54): open from the start until the user closes it after the end. */
  const [importing, setImporting] = useState<Importing | null>(null);
  const busy = importing !== null && importing.result === null;
  const { running } = useModel(routes);
  // The run state is read only while the menu is open, not all the time from the top bar.
  useEffect(() => (open ? routes.watch() : undefined), [open, routes]);
  const mayImport = props.rights.edit && props.rights.run;
  const importReason = !mayImport ? IMPORT_HINT : busy ? IMPORT_RUNNING : running ? RUNNING_HINT : null;
  // "As new" asks about what it deletes only (function 53: mavlink's layers and vehicles stay).
  const gone = asNewDeletions({ layers: picture.simulationLayers(), objects: picture.simulationObjects() });

  /** The focus back on the Simulation button, as the Popover leaves it to the plugin. */
  const close = () => {
    setOpen(false);
    anchor.current?.querySelector('button')?.focus();
  };

  /** A problem shows in the menu, opened again for it. */
  const tell = (text: string | null) => {
    setProblem(text);
    if (text !== null) setOpen(true);
  };

  const exportNow = async (): Promise<void> => {
    tell(null);
    const answer = await server.get('scenario-state');
    const state = answer.ok ? parseState(answer.body) : null;
    if (state === null) {
      tell(answer.ok ? 'The server answered something the export cannot read' : answer.message);
      return;
    }
    // The cameras last (function 55): without uav-simulation, or refused, the file has none and the export says why.
    let cameras: unknown;
    let without: string | null = null;
    try {
      const service = await props.cameras().catch(() => {
        throw new Error(NOT_INSTALLED);
      });
      cameras = await service.exportCameras();
    } catch (e) {
      without = reason(e);
    }
    const scenario = buildScenario(name.trim() === '' ? 'Simulation' : name.trim(), picture.simulationLayers(), picture.simulationObjects(), state, new Date(), cameras);
    download(fileName(scenario.name), JSON.stringify(scenario, null, 2));
    if (without !== null) tell(`Exported without cameras: ${without}`);
  };

  const run = async (scenario: Scenario, how: ImportMode): Promise<void> => {
    tell(null);
    setImporting({ name: scenario.name, progress: null, result: null });
    if (how === 'new') {
      const reset = await server.post('routes/reset', {});
      if (!reset.ok) {
        setImporting(null);
        tell(`The simulation could not be reset: ${reset.message}`);
        return;
      }
    }
    const current = { layers: picture.simulationLayers(), objects: picture.simulationObjects() };
    // A sensor on a vehicle of this server keeps its vehicle (M11-S2).
    const vehicles = new Set(current.objects.filter(isVehicle).map((o) => o.id));
    const remapped = remapWithIds(scenario, undefined, vehicles);
    // The cameras' service, asked when the file has cameras, and for "As new", which removes the cameras there even
    // when the file has none (function 55; owner, ARA A).
    const service: UavSimulationScenario | null = scenario.cameras === undefined && how !== 'new' ? null : await props.cameras().catch(() => null);
    const progress = (now: ImportProgress) => {
      setImporting((was) => (was === null ? was : { ...was, progress: now }));
    };
    const done = await importScenario(props.changes, server, current, remapped.scenario, how, progress, IN_FLIGHT, { service, ids: remapped.ids });
    setImporting((was) => (was === null ? was : { ...was, result: done }));
  };

  const items: MenuItem[] = [
    { id: 'export', label: 'Export simulation…', icon: Download, disabled: busy },
    { id: 'import', label: 'Import simulation…', icon: Upload, disabled: importReason !== null || busy },
  ];

  return (
    <span ref={anchor} className="simulator-scenario">
      <Button icon={Clapperboard} expanded={open} hasPopup="menu" onClick={() => { if (open) close(); else setOpen(true); }}>
        Simulation
      </Button>
      <Popover open={open} label="Simulation" onClose={close}>
        <div className="simulator-scenario-menu">
          <Menu
            label="Simulation"
            items={items}
            onChoose={(id) => {
              setOpen(false);
              if (id === 'export') {
                setExporting(true);
              } else {
                file.current?.click();
              }
            }}
          />
          {importReason === null ? null : <p className="simulator-muted">{importReason}</p>}
          {problem === null ? null : <Notice severity="warning">{problem}</Notice>}
        </div>
      </Popover>
      <input
        ref={file}
        type="file"
        accept=".json,application/json"
        aria-label="Simulation file"
        hidden
        onChange={(e) => {
          const chosen = e.currentTarget.files?.[0];
          e.currentTarget.value = '';
          if (chosen === undefined) return;
          void chosen.text().then((text) => {
            const read = readScenario(text);
            if ('error' in read) {
              tell(read.error);
            } else {
              tell(null);
              setMode('new');
              setLoaded(read.scenario);
            }
          });
        }}
      />
      <ConfirmDialog
        open={exporting}
        title="Export simulation"
        message={<TextField label="Simulation name" value={name} onChange={setName} autoComplete="off" />}
        confirmLabel="Export"
        onCancel={() => { setExporting(false); }}
        onConfirm={() => {
          setExporting(false);
          void exportNow();
        }}
      />
      <ConfirmDialog
        open={loaded !== null && !confirming}
        title={`Import ${loaded?.name ?? 'simulation'}`}
        message={
          <>
            <p>{`${count(loaded?.layers.length ?? 0, 'layer')} and ${count(loaded?.objects.length ?? 0, 'object')}.`}</p>
            <Select
              label="Import"
              value={mode}
              options={[{ value: 'new', label: 'As new' }, { value: 'merge', label: 'Merge' }]}
              onChange={setMode}
            />
          </>
        }
        confirmLabel="Import"
        onCancel={() => { setLoaded(null); }}
        onConfirm={() => {
          if (loaded === null) return;
          if (mode === 'new') {
            setConfirming(true);
          } else {
            setLoaded(null);
            void run(loaded, 'merge');
          }
        }}
      />
      <ConfirmDialog
        open={loaded !== null && confirming}
        title="Import as new"
        message={`Delete ${count(gone.layers.length, 'layer')} and ${count(gone.objects.length, 'object')} of Simulation?`}
        confirmLabel="Delete and import"
        danger
        onCancel={() => {
          setConfirming(false);
          setLoaded(null);
        }}
        onConfirm={() => {
          const scenario = loaded;
          setConfirming(false);
          setLoaded(null);
          if (scenario !== null) void run(scenario, 'new');
        }}
      />
      {importing === null ? null : (
        <ImportDialog
          importing={importing}
          onClose={() => {
            setImporting(null);
            anchor.current?.querySelector('button')?.focus();
          }}
        />
      )}
    </span>
  );
}

interface Importing {
  readonly name: string;
  readonly progress: ImportProgress | null;
  readonly result: ImportResult | null;
}

/**
 * The Import dialog while the import runs and after (function 54): a bar, "n of N" and the step's
 * name; its Close button greyed and Escape ignored until the end, then the result: "Done: n created,
 * m deleted", the layers kept and the refusals.
 */
function ImportDialog(props: { readonly importing: Importing; readonly onClose: () => void }) {
  const { name, progress, result } = props.importing;
  const box = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const dialog = box.current;
    if (dialog === null) return undefined;
    const modal = typeof dialog.showModal === 'function';
    if (modal) dialog.showModal();
    else dialog.setAttribute('open', '');
    return () => {
      if (modal && dialog.open) dialog.close();
    };
  }, []);
  const done = progress?.done ?? 0;
  const total = progress?.total ?? 0;
  return (
    <dialog
      ref={box}
      className="simulator-import"
      aria-label={`Import ${name}`}
      onCancel={(e) => {
        e.preventDefault(); // Escape: closed only by its button, and only at the end
        if (result !== null) props.onClose();
      }}
    >
      <h2 className="simulator-heading">{`Import ${name}`}</h2>
      {result === null ? (
        <>
          <progress className="simulator-progress" aria-label="Import progress" max={Math.max(total, 1)} value={done} />
          <p className="simulator-text">{`${progress?.step ?? 'Starting'}: ${String(done)} of ${String(total)}`}</p>
        </>
      ) : (
        <Notice severity={result.refusals.length === 0 && result.stopped === null ? 'info' : 'warning'}>
          <div>{`Done: ${String(result.created)} created, ${String(result.deleted)} deleted`}</div>
          {result.stopped === null ? null : <div>{result.stopped}</div>}
          {result.notes.length === 0 ? null : (
            <ul aria-label="Notes">
              {result.notes.map((k) => <li key={k}>{k}</li>)}
            </ul>
          )}
          {result.refusals.length === 0 ? null : (
            <ul aria-label="Refused">
              {result.refusals.map((r, i) => <li key={`${String(i)} ${r}`}>{r}</li>)}
            </ul>
          )}
        </Notice>
      )}
      <div className="simulator-actions">
        <Button disabled={result === null} onClick={props.onClose}>
          Close
        </Button>
      </div>
    </dialog>
  );
}
