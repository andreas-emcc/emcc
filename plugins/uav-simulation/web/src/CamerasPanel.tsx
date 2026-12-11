// The Cameras panel (brief function 11), in Simulation only: the list of cameras with their state,
// pointing mode and Start or Stop (for users with run), and the open camera's form (for users with
// edit; read only for the others) showing only the chosen mode's fields. The limits are the server's:
// a value outside them comes back with the server's message at the field (criterion 14). The form's
// Output lists the channels that take the pose (function 9); one taken by another camera is shown as
// taken (U10), and a chosen one that is gone stays, as missing (C1, C4). M10's V1: "New camera" at the
// list's head (function 15), "Select on map" for Track a point (function 16), and a refused command's
// message at its field when the form shows that field, else at the top, never lost (function 17).
// V5: Export and Import of the cameras' file, the import's report, and "Use selection" at the platform
// of a camera kept with "Platform missing" (function 19).
import { useEffect, useRef, useState } from 'react';
import { Button, Checkbox, ConfirmDialog, Notice, Select, TextField } from '@emc2/plugin-sdk';
import type { Uuid } from '@emc2/plugin-sdk';
import { CAMERAS_FILE, cameraName, FRAME_SIZES, linkMark, linkNotice, MODE_LABELS, modeLabel, outputLabel, SOFTNESS_LABELS, STATE_LABELS, useCameras } from './cameras.ts';
import type { CameraInfo, CamerasModel, Failure, Mode, OutputInfo, SelectedTrack, Settings } from './cameras.ts';
import { useFieldOfView } from './fieldOfView.ts';
import type { FieldOfViewModel } from './fieldOfView.ts';

export const CAMERAS_TITLE = 'Cameras';

export interface Rights {
  readonly edit: boolean;
  readonly run: boolean;
}

export const EDIT_HINT = 'You may look at the cameras, not change them';

/** Function 15: why the panel's "New camera" is off. */
export const SELECT_TRACK_HINT = 'Select one track in Simulation first';

/** Function 19: why Export is off. */
export const NO_CAMERAS_HINT = 'No cameras to export';

/** Function 19: why Start is off for a camera kept with "Platform missing". */
export const PLATFORM_MISSING_HINT = "The platform is missing: select a track, then Use selection in the camera's form";
/** M11's V3 (function 34): a gone platform is replaced the same way, not by a new camera. */
export const PLATFORM_GONE_HINT = "The platform is gone: select another track, then Use selection in the camera's form";

/** Function 19: saves `text` as a file in the browser's downloads, as the simulator's scenario does. */
export function download(name: string, text: string): void {
  const url = URL.createObjectURL(new Blob([text], { type: 'application/json' }));
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  link.click();
  URL.revokeObjectURL(url);
}

/** Function 16: a picked point's degrees are kept to 6 decimals, about 0.1 m. */
function rounded(degrees: number): string {
  return String(Math.round(degrees * 1e6) / 1e6);
}

const MODE_OPTIONS = (Object.keys(MODE_LABELS) as Mode[]).map((m) => ({ value: m, label: MODE_LABELS[m] }));
const SIZE_OPTIONS = FRAME_SIZES.map((s) => ({ value: s, label: s.replace('x', ' × ') }));
const SOFTNESS_OPTIONS = SOFTNESS_LABELS.map((label, value) => ({ value: String(value), label }));

/** A number field of the form: the key the server knows it by, its label and unit. */
interface NumberField {
  readonly key: NumberKey;
  readonly label: string;
}

type NumberKey =
  | 'pointLon'
  | 'pointLat'
  | 'pointHeight'
  | 'azimuth'
  | 'depression'
  | 'sectorStart'
  | 'sectorEnd'
  | 'sweepRate'
  | 'horizontalFov'
  | 'frameRate'
  | 'height'
  | SwayKey;

type SwayKey = 'swayAmplitude' | 'swayMinFrequency' | 'swayMaxFrequency' | 'swayJoltsPerMinute' | 'swayJoltStrength' | 'swayJoltDecay' | 'swaySeed';

/** Only the chosen mode's fields (brief function 11, as visibleWhen does in a settings form). */
const MODE_FIELDS: Readonly<Record<Mode, readonly NumberField[]>> = {
  trackPoint: [
    { key: 'pointLon', label: 'Longitude (°)' },
    { key: 'pointLat', label: 'Latitude (°)' },
    { key: 'pointHeight', label: "Point's height (m)" },
  ],
  trackObject: [{ key: 'pointHeight', label: "Target's height where it has none (m)" }],
  fixed: [
    { key: 'azimuth', label: 'Azimuth (°)' },
    { key: 'depression', label: 'Depression (°)' },
  ],
  sweep: [
    { key: 'sectorStart', label: 'Sector start (°)' },
    { key: 'sectorEnd', label: 'Sector end (°)' },
    { key: 'sweepRate', label: 'Sweep rate (°/s)' },
    { key: 'depression', label: 'Depression (°)' },
  ],
  // M11, function 30: no fields of its own; Fixed angles' azimuth and depression are shown greyed, as the start.
  controlled: [],
};

/** Controlled's start until the first command (U14): Fixed angles' fields, shown greyed. */
const CONTROLLED_START: readonly NumberField[] = MODE_FIELDS.fixed;

const COMMON_FIELDS: readonly NumberField[] = [
  { key: 'horizontalFov', label: 'Horizontal field of view (°)' },
  { key: 'frameRate', label: 'Frame rate (frames a second)' },
  { key: 'height', label: 'Height where the platform has none (m)' },
];

/** The micro sway's fields (M9.2's V3), shown while it is on. */
const SWAY_FIELDS: readonly NumberField[] = [
  { key: 'swayAmplitude', label: 'Sway amplitude (°)' },
  { key: 'swayMinFrequency', label: 'Sway lowest frequency (Hz)' },
  { key: 'swayMaxFrequency', label: 'Sway highest frequency (Hz)' },
  { key: 'swayJoltsPerMinute', label: 'Jolts a minute' },
  { key: 'swayJoltStrength', label: 'Jolt strength (°)' },
  { key: 'swayJoltDecay', label: 'Jolt decay (s)' },
  { key: 'swaySeed', label: 'Sway seed' },
];

type Draft = Readonly<Record<NumberKey, string>>;

/**
 * Brief section 5: Track a point's point defaults to the platform's position when the mode is chosen.
 * The draft with that position in the point's boxes when the mode is Track a point and both are empty.
 */
function withDefaultPoint(draft: Draft, mode: Mode, at: readonly [number, number] | null): Draft {
  if (mode !== 'trackPoint' || at === null || draft.pointLon.trim() !== '' || draft.pointLat.trim() !== '') return draft;
  return { ...draft, pointLon: String(at[0]), pointLat: String(at[1]) };
}

function draftOf(s: Settings): Draft {
  return {
    pointLon: s.point === null ? '' : String(s.point[0]),
    pointLat: s.point === null ? '' : String(s.point[1]),
    pointHeight: String(s.pointHeight),
    azimuth: String(s.azimuth),
    depression: String(s.depression),
    sectorStart: String(s.sectorStart),
    sectorEnd: String(s.sectorEnd),
    sweepRate: String(s.sweepRate),
    horizontalFov: String(s.horizontalFov),
    frameRate: String(s.frameRate),
    height: String(s.height),
    swayAmplitude: String(s.swayAmplitude),
    swayMinFrequency: String(s.swayMinFrequency),
    swayMaxFrequency: String(s.swayMaxFrequency),
    swayJoltsPerMinute: String(s.swayJoltsPerMinute),
    swayJoltStrength: String(s.swayJoltStrength),
    swayJoltDecay: String(s.swayJoltDecay),
    swaySeed: String(s.swaySeed),
  };
}

/** The server's field for a form field: the point's two boxes are the server's `point`. */
function serverField(key: NumberKey): string {
  return key === 'pointLon' || key === 'pointLat' ? 'point' : key;
}

function number(text: string): number | null {
  const n = Number(text.trim().replace(',', '.'));
  return text.trim() === '' || !Number.isFinite(n) ? null : n;
}

export function CamerasPanel(props: { readonly model: CamerasModel; readonly rights: Rights; readonly fieldOfView: FieldOfViewModel }) {
  const { model, rights } = props;
  const state = useCameras(model);
  const file = useRef<HTMLInputElement>(null);
  const fieldOfView = useFieldOfView(props.fieldOfView);
  useEffect(() => model.watch(), [model]);
  const open = state.cameras?.find((c) => c.id === state.open) ?? null;
  // Function 17: a failure the open form does not show (no field, another camera, or New camera's) is shown here.
  const failure = state.failure;
  const atTop = failure !== null && (failure.field === null || open === null || failure.camera !== open.id);
  const track = state.track;
  const onTrack = track === null ? undefined : state.cameras?.find((c) => c.platform === track.id);
  const trackName = track?.name ?? 'the selected track';

  return (
    // SDK 1.8.0 part C: the shell's head shows the title, so the panel shows no inner heading.
    <section className="uav-simulation-frame" aria-label={CAMERAS_TITLE}>
      <div className="uav-simulation-panel">
        {rights.edit ? (
          // Function 15: as the simulator's "New sensor"; a track that has a camera opens it (U2).
          <div className="uav-simulation-buttons">
            <Button
              disabled={track === null || state.busy}
              title={track === null ? SELECT_TRACK_HINT : onTrack === undefined ? `Make a camera on ${trackName}` : `Open the camera on ${trackName}`}
              onClick={() => {
                if (track === null) return;
                if (onTrack === undefined) void model.newCamera(track.id);
                else model.openCamera(onTrack.id);
              }}
            >
              New camera
            </Button>
            {/* Function 19: the cameras' own file (Q12 A). */}
            <Button
              disabled={state.busy || state.cameras === null || state.cameras.length === 0}
              title={state.cameras?.length === 0 ? NO_CAMERAS_HINT : 'Save every camera to a file'}
              onClick={() => {
                void model.exportCameras().then((text) => {
                  if (text !== null) download(CAMERAS_FILE, text);
                });
              }}
            >
              Export
            </Button>
            <Button disabled={state.busy} title="Add the cameras of a file" onClick={() => file.current?.click()}>
              Import
            </Button>
            <input
              ref={file}
              type="file"
              accept=".json,application/json"
              aria-label="Cameras file"
              hidden
              onChange={(e) => {
                const chosen = e.currentTarget.files?.[0];
                e.currentTarget.value = '';
                if (chosen !== undefined) void model.importCameras(chosen);
              }}
            />
          </div>
        ) : (
          <Notice>{EDIT_HINT}</Notice>
        )}
        {/* Function 18: for every user, read-only ones too, since it changes nothing shared. */}
        <Checkbox
          label="Show fields of view"
          checked={fieldOfView.show}
          onChange={(on) => {
            props.fieldOfView.setShow(on);
          }}
        />
        {state.readError === null ? null : <Notice severity="warning">{state.readError}</Notice>}
        {failure !== null && atTop ? <Notice severity="error">{failure.message}</Notice> : null}
        {state.report === null ? null : (
          <Notice severity={state.report.lines.some((l) => l.missing.length > 0) ? 'warning' : 'info'}>
            <div>Imported {state.report.lines.length === 1 ? '1 camera' : `${String(state.report.lines.length)} cameras`}, each stopped:</div>
            <ul aria-label="Imported cameras">
              {state.report.lines.map((l) => <li key={l.camera}>{l.text}</li>)}
            </ul>
            <Button onClick={() => { model.closeReport(); }}>Close</Button>
          </Notice>
        )}
        {state.cameras === null ? (
          state.readError === null ? <p className="uav-simulation-muted">Loading the cameras…</p> : null
        ) : state.cameras.length === 0 ? (
          <p className="uav-simulation-muted">No cameras. Select one track in Simulation, then choose New camera.</p>
        ) : (
          <ul className="uav-simulation-list" aria-label="Cameras">
            {state.cameras.map((c) => (
              <li key={c.id} className="uav-simulation-row" aria-label={cameraName(c)}>
                <Button variant={c.id === state.open ? 'primary' : 'normal'} onClick={() => { model.openCamera(c.id === state.open ? null : c.id); }}>
                  {cameraName(c)}
                </Button>
                <span className="uav-simulation-state">{STATE_LABELS[c.state]}</span>
                {/* What the output link says, ready ones included (e.g. fmv's "WMS: …"), on hover: a mouse-only convenience.
                    The form's notice (role status) shows it to every user, keyboard and screen readers included. */}
                <span className="uav-simulation-muted" title={linkNotice(c)?.text}>
                  {modeLabel(c)} · {outputLabel(c)}
                </span>
                {rights.run ? (
                  c.running ? (
                    <Button disabled={state.busy} onClick={() => void model.stop(c.id)}>Stop</Button>
                  ) : (
                    <Button
                      disabled={state.busy || c.state === 'platformGone' || c.state === 'platformMissing'}
                      title={
                        c.state === 'platformGone'
                          ? PLATFORM_GONE_HINT
                          : c.state === 'platformMissing'
                            ? PLATFORM_MISSING_HINT
                            : 'Start the camera'
                      }
                      onClick={() => void model.start(c.id)}
                    >
                      Start
                    </Button>
                  )
                ) : null}
              </li>
            ))}
          </ul>
        )}
        {open === null ? null : (
          <CameraForm
            key={open.id}
            camera={open}
            cameras={state.cameras ?? []}
            outputs={state.outputs}
            model={model}
            rights={rights}
            failure={state.failure}
            busy={state.busy}
            selection={state.selection}
            track={state.track}
            canPick={state.canPick}
          />
        )}
      </div>
    </section>
  );
}

/** The Output select's value for no output. */
const NONE = '';

/** The Output select's options: none, the outputs on offer (one another camera chose is taken, U10), and the camera's own missing one (C1). */
function outputOptions(camera: CameraInfo, cameras: readonly CameraInfo[], outputs: readonly OutputInfo[]) {
  const options: { value: string; label: string; disabled?: boolean }[] = [{ value: NONE, label: 'None' }];
  for (const o of outputs) {
    if (o.camera === null || o.camera === camera.id) {
      options.push({ value: o.id, label: `${o.name}${linkMark(o.state)}` });
    } else {
      const by = cameras.find((c) => c.id === o.camera);
      options.push({ value: o.id, label: `${o.name} (used by ${by === undefined ? 'another camera' : cameraName(by)})`, disabled: true });
    }
  }
  if (camera.settings.output !== null && !outputs.some((o) => o.id === camera.settings.output)) {
    options.push({ value: camera.settings.output, label: `${camera.outputName ?? camera.settings.output} (missing)` });
  }
  return options;
}

function CameraForm(props: {
  readonly camera: CameraInfo;
  readonly cameras: readonly CameraInfo[];
  readonly outputs: readonly OutputInfo[];
  readonly model: CamerasModel;
  readonly rights: Rights;
  readonly failure: Failure | null;
  readonly busy: boolean;
  readonly selection: readonly Uuid[];
  /** Function 19: the selection when it is one Simulation track, for "Use selection" at a missing platform. */
  readonly track: SelectedTrack | null;
  readonly canPick: boolean;
}) {
  const { camera, model, rights } = props;
  // The server's message is this form's only when it was for this camera (function 17).
  const failure = props.failure !== null && props.failure.camera === camera.id ? props.failure : null;
  const [mode, setMode] = useState<Mode>(camera.settings.mode);
  const [draft, setDraft] = useState<Draft>(() => withDefaultPoint(draftOf(camera.settings), camera.settings.mode, camera.platformPosition));
  const chooseMode = (next: Mode): void => {
    setMode(next);
    setDraft(withDefaultPoint(draft, next, camera.platformPosition));
  };
  const [frameSize, setFrameSize] = useState(camera.settings.frameSize);
  const [mission, setMission] = useState(camera.settings.mission);
  const [target, setTarget] = useState<Uuid | null>(camera.settings.target);
  const [output, setOutput] = useState<string>(camera.settings.output ?? NONE);
  const [sway, setSway] = useState(camera.settings.sway);
  const [overlay, setOverlay] = useState(camera.settings.overlay);
  const [models, setModels] = useState(camera.settings.models);
  const [softness, setSoftness] = useState(String(camera.settings.modelSoftness));
  // Function 19: a camera kept with "Platform missing" takes the selected track as its platform, saved with Save.
  const [platform, setPlatform] = useState<SelectedTrack | null>(null);
  const platformMissing = camera.platform === null;
  const [typing, setTyping] = useState<Partial<Record<NumberKey, string>>>({});
  const [removing, setRemoving] = useState(false);
  const [picking, setPicking] = useState(false);
  const picker = useRef<AbortController | null>(null);
  // A pick still running when the form closes ends as Escape does.
  useEffect(() => () => picker.current?.abort(), []);
  const readOnly = !rights.edit;
  const fields = [...MODE_FIELDS[mode], ...COMMON_FIELDS];
  const swayFields = sway ? SWAY_FIELDS : [];
  const one = props.selection.length === 1 ? props.selection[0] : undefined;
  const selectable = one !== undefined && one !== camera.platform;
  // Function 17: the fields that show the server's message; any other comes at the form's top.
  const atField = new Set<string>([
    ...[...fields, ...swayFields].map((f) => serverField(f.key)),
    'mission',
    'output',
    ...(mode === 'trackObject' ? ['target'] : []),
    'platform',
  ]);
  const topError = failure !== null && failure.field !== null && !atField.has(failure.field) ? failure.message : null;

  const errorAt = (key: string): string | undefined => typing[key as NumberKey] ?? (failure?.field === key ? failure.message : undefined);
  const notice = linkNotice(camera);

  /** Function 16: one click on the map fills the point's two boxes, unsaved; Escape or a right-click leaves them. */
  const pick = async (): Promise<void> => {
    picker.current?.abort();
    const abort = new AbortController();
    picker.current = abort;
    setPicking(true);
    const at = await model.pickPoint(abort.signal);
    if (abort.signal.aborted) return; // the form closed, or a new pick began
    picker.current = null;
    setPicking(false);
    if (at === null) return;
    setDraft((d) => ({ ...d, pointLon: rounded(at[0]), pointLat: rounded(at[1]) }));
    setTyping((t) => Object.fromEntries(Object.entries(t).filter(([k]) => k !== 'pointLon' && k !== 'pointLat')));
    if (failure?.field === 'point') model.dismissFailure();
  };

  const targetError = errorAt('target');
  const platformError = errorAt('platform');
  const missionError = errorAt('mission');
  const outputError = errorAt('output');

  const numberField = (f: NumberField) => {
    const error = errorAt(f.key) ?? (f.key === 'pointLon' ? errorAt(serverField(f.key)) : undefined);
    return (
      <TextField
        key={f.key}
        label={f.label}
        value={draft[f.key]}
        inputMode="decimal"
        autoComplete="off"
        spellCheck={false}
        data
        readOnly={readOnly}
        onChange={(v) => {
          setDraft({ ...draft, [f.key]: v });
          // The server's message was for the value it saw; a new value clears it.
          if (failure?.field === serverField(f.key)) model.dismissFailure();
        }}
        {...(error === undefined ? {} : { error })}
      />
    );
  };

  const save = (): void => {
    const wrong: Partial<Record<NumberKey, string>> = {};
    const values: Partial<Record<NumberKey, number>> = {};
    for (const f of [...fields, ...swayFields]) {
      const n = number(draft[f.key]);
      if (n === null) wrong[f.key] = 'Type a number';
      else values[f.key] = n;
    }
    setTyping(wrong);
    if (Object.keys(wrong).length > 0) return;
    const patch: Record<string, unknown> = { mode, frameSize, mission, output: output === NONE ? null : output, overlay, models, modelSoftness: Number(softness), sway };
    for (const f of [...fields, ...swayFields]) {
      if (f.key !== 'pointLon' && f.key !== 'pointLat') patch[f.key] = values[f.key];
    }
    if (mode === 'trackPoint') patch['point'] = [values.pointLon, values.pointLat];
    if (mode === 'trackObject') patch['target'] = target;
    if (platform !== null) patch['platform'] = platform.id;
    void model.save(camera.id, patch);
  };

  return (
    <form
      className="uav-simulation-form"
      aria-label={`Camera on ${cameraName(camera)}`}
      onSubmit={(e) => {
        e.preventDefault();
        if (!readOnly) save();
      }}
    >
      <h3 className="uav-simulation-heading">Camera on {cameraName(camera)}</h3>
      <p className="uav-simulation-muted">
        {STATE_LABELS[camera.state]} · {camera.poses} poses · {camera.sent} sent
      </p>
      {camera.notSent === null ? null : <Notice severity="warning">Not sent: {camera.notSent}</Notice>}
      {topError === null ? null : <Notice severity="error">{topError}</Notice>}
      {/* M11's V3 (function 34): the platform is a field like the target, with Use selection at any time; a
          missing one (function 19) shows what it was. */}
      <div className="uav-simulation-target">
        <TextField
          label="Platform"
          value={platform !== null ? (platform.name ?? 'The selected track') : platformMissing ? '' : (camera.platformName ?? 'A track without a name')}
          placeholder={`Missing${camera.platformName === null ? '' : `: was ${camera.platformName}`}`}
          readOnly
          onChange={() => undefined}
          {...(platformError === undefined ? {} : { error: platformError })}
        />
        {readOnly ? null : (
          <Button
            // Function 34 (SDK 1.13.0): a name of its own beside the target's, starting with the visible text.
            label="Use selection as the platform"
            // The platform itself selected: off, unless a new one is chosen, which it then takes back.
            disabled={props.track === null || (props.track.id === camera.platform && platform === null)}
            title={
              props.track === null
                ? 'Select one track in Simulation first'
                : props.track.id !== camera.platform
                  ? 'Put the camera on the selected track'
                  : platform === null
                    ? 'The selected track is the platform already'
                    : 'Keep the camera on its platform'
            }
            onClick={() => {
              setPlatform(props.track === null || props.track.id === camera.platform ? null : props.track);
              if (failure?.field === 'platform') model.dismissFailure();
            }}
          >
            Use selection
          </Button>
        )}
      </div>
      <Select label="Pointing mode" value={mode} options={MODE_OPTIONS} disabled={readOnly} onChange={chooseMode} />
      {mode === 'trackObject' ? (
        <div className="uav-simulation-target">
          <TextField
            label="Target"
            value={target === null ? '' : target === camera.settings.target ? (camera.targetName ?? 'An object without a name') : 'The selected object'}
            placeholder="Select one object on the map"
            readOnly
            onChange={() => undefined}
            {...(targetError === undefined ? {} : { error: targetError })}
          />
          {readOnly ? null : (
            <Button
              label="Use selection as the target"
              disabled={!selectable}
              title={selectable ? 'Track the selected object' : 'Select one object on the map, not the platform'}
              onClick={() => {
                if (one !== undefined) setTarget(one);
              }}
            >
              Use selection
            </Button>
          )}
        </div>
      ) : null}
      {mode === 'controlled' ? (
        <>
          <div className="uav-simulation-start">
            {CONTROLLED_START.map((f) => (
              <TextField key={f.key} label={f.label} value={draft[f.key]} data disabled onChange={() => undefined} />
            ))}
          </div>
          <p className="uav-simulation-muted">
            Points as Fixed angles until the first command from the camera control channel, then as the commands say; it keeps the last one.
          </p>
        </>
      ) : null}
      {fields.map((f) =>
        f.key === 'pointLat' && props.canPick && !readOnly ? (
          <div key={f.key} className="uav-simulation-point">
            {numberField(f)}
            <Button
              disabled={picking}
              title={picking ? 'Click the point on the map; Escape cancels' : 'Click the map to set the point'}
              onClick={() => void pick()}
            >
              {picking ? 'Click on the map…' : 'Select on map'}
            </Button>
          </div>
        ) : (
          numberField(f)
        ),
      )}
      <Select label="Frame size" value={frameSize} options={SIZE_OPTIONS} disabled={readOnly} onChange={setFrameSize} />
      <TextField
        label="Mission"
        value={mission}
        placeholder="None"
        readOnly={readOnly}
        onChange={(v) => {
          setMission(v);
          if (failure?.field === 'mission') model.dismissFailure();
        }}
        {...(missionError === undefined ? {} : { error: missionError })}
      />
      <Select
        label="Output"
        value={output}
        options={outputOptions(camera, props.cameras, props.outputs)}
        disabled={readOnly}
        onChange={(v) => {
          setOutput(v);
          if (failure?.field === 'output') model.dismissFailure();
        }}
      />
      {outputError === undefined ? null : <Notice severity="error">{outputError}</Notice>}
      <Checkbox
        label="Burn the camera's data into the video"
        checked={overlay}
        disabled={readOnly}
        onChange={(v) => {
          setOverlay(v);
          if (failure?.field === 'overlay') model.dismissFailure();
        }}
      />
      <Checkbox
        label="Show the simulated tracks as 3D models"
        checked={models}
        disabled={readOnly}
        onChange={(v) => {
          setModels(v);
          if (failure?.field === 'models') model.dismissFailure();
        }}
      />
      {models ? (
        <Select
          label="Model softness"
          value={softness}
          options={SOFTNESS_OPTIONS}
          disabled={readOnly}
          onChange={(v) => {
            setSoftness(v);
            if (failure?.field === 'modelSoftness') model.dismissFailure();
          }}
        />
      ) : null}
      <Checkbox
        label="Micro sway"
        checked={sway}
        disabled={readOnly}
        onChange={(v) => {
          setSway(v);
          if (failure?.field === 'sway') model.dismissFailure();
        }}
      />
      {swayFields.map((f) => numberField(f))}
      {output === camera.settings.output && notice !== null ? <Notice severity={notice.severity}>{notice.text}</Notice> : null}
      {props.outputs.length === 0 && camera.settings.output === null ? (
        <p className="uav-simulation-muted">No output takes camera poses. An admin adds an output link to fmv.</p>
      ) : null}
      {readOnly ? null : (
        <div className="uav-simulation-buttons">
          <Button type="submit" variant="primary" disabled={props.busy}>
            Save
          </Button>
          <Button variant="danger" disabled={props.busy} onClick={() => { setRemoving(true); }}>
            Remove
          </Button>
        </div>
      )}
      <ConfirmDialog
        open={removing}
        title="Remove camera"
        message={`Remove the camera on ${cameraName(camera)}? Its settings are lost.`}
        confirmLabel="Remove"
        danger
        onCancel={() => { setRemoving(false); }}
        onConfirm={() => {
          setRemoving(false);
          void model.remove(camera.id);
        }}
      />
    </form>
  );
}
