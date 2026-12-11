import { useEffect, useState } from 'react';
import { Button, Notice, Select, TextField, type SelectOption, type SettingsFieldProps } from '@emc2/plugin-sdk';
import { useStore, type Store } from './store.ts';

/** How often a shown layer field reads the source again: the tile count and the reason change as the cameras fly. */
export const SOURCE_POLL_MILLISECONDS = 5000;

/**
 * The controls' labels: the properties' titles in `plugin.json`. The shell shows the title above a
 * drawn field, so the controls hide theirs (SDK 1.10.0's `hideLabel`, CR-0056 addendum) and keep it
 * for screen readers, the same word the user sees (the owner, in PCA-fmv's session).
 */
export const LAYER_LABEL = 'Layer';
export const FORMAT_LABEL = 'Format';
export const CACHE_SIZE_LABEL = 'Cache size';
export const CACHE_UNIT_LABEL = 'Unit';

/** The formats `fmv` reads (brief section 11 function 36). */
export const READABLE_FORMATS = ['image/jpeg', 'image/png'] as const;

/** One named layer of the last capabilities. */
export interface WmsLayer {
  readonly name: string;
  readonly title: string;
  readonly crs: readonly string[];
}

/** What `GET /wms/source` and `POST /wms/capabilities` answer (M10 F9, function 37). */
export interface WmsSource {
  /** The saved server's address, or null. */
  readonly url: string | null;
  /** The last capabilities, with the address they came from; null before the first Get layers. */
  readonly capabilities: {
    readonly url: string;
    readonly at: string;
    readonly layers: readonly WmsLayer[];
    readonly formats: readonly string[];
  } | null;
  /** Why the last Get layers gave none. */
  readonly capabilitiesReason: string | null;
  readonly tiles: {
    /** The block entries in fmv's plugin cache (M11, function 50). */
    readonly blocks: number;
    /** The plugin cache's bytes, as ECore counts them (function 50). */
    readonly bytes: number;
    readonly fetched: number;
    /** The cache's size setting, in MB (M11, function 48). */
    readonly limitMegabytes: number;
    /** Why fetched tiles are not kept now, e.g. "the drive is nearly full" (function 50). */
    readonly notKeeping: string | null;
  };
  /** Function 33's reason, while the source does not work. */
  readonly reason: { readonly text: string; readonly since: string } | null;
}

export interface WmsSourceState {
  readonly source: WmsSource | null;
  /** Get layers is under way. */
  readonly asking: boolean;
  /** The server part could not be asked. */
  readonly error: string | null;
}

/** The two fields' shared state: the source, read once when a field shows and again after Get layers. */
export function createWmsSourceStore(
  serverBase: string,
  fetchFn: typeof fetch = (...a) => globalThis.fetch(...a),
): Store<WmsSourceState> & {
  load(): void;
  ask(): void;
} {
  let state: WmsSourceState = { source: null, asking: false, error: null };
  const listeners = new Set<() => void>();
  const set = (next: WmsSourceState): void => {
    state = next;
    for (const l of [...listeners]) l();
  };
  const answer = async (response: Response): Promise<void> => {
    if (response.ok) {
      set({
        source: (await response.json()) as WmsSource,
        asking: false,
        error: null,
      });
    } else {
      const body = (await response.json().catch(() => null)) as {
        reason?: string;
      } | null;
      set({
        ...state,
        asking: false,
        error: body?.reason ?? `The server answered ${String(response.status)}`,
      });
    }
  };
  const failed = (): void => {
    set({ ...state, asking: false, error: 'The server could not be reached' });
  };
  return {
    subscribe(listener) {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    get: () => state,
    load() {
      fetchFn(`${serverBase}wms/source`).then(answer, failed);
    },
    ask() {
      if (state.asking) return;
      set({ ...state, asking: true, error: null });
      fetchFn(`${serverBase}wms/capabilities`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: '{}',
      }).then(answer, failed);
    },
  };
}

type SourceStore = ReturnType<typeof createWmsSourceStore>;

function text(v: unknown): string {
  return typeof v === 'string' ? v : '';
}

/** The capabilities when they are the saved server's, else null. */
function offer(source: WmsSource | null) {
  const caps = source?.capabilities ?? null;
  return caps !== null && caps.url === source?.url ? caps : null;
}

/** The tile count and F3's reason, below the layer (function 36; M11 function 50: "<size> MB of <limit> kept (<n> blocks)"). */
function SourceState(props: { readonly source: WmsSource | null }) {
  const s = props.source;
  if (s === null) return null;
  const mb = (s.tiles.bytes / 1_048_576).toFixed(1);
  const blocks = `${String(s.tiles.blocks)} ${s.tiles.blocks === 1 ? 'block' : 'blocks'}`;
  const notKeeping = s.tiles.notKeeping === null ? '' : `; not keeping tiles (${s.tiles.notKeeping})`;
  return (
    <div className="fmv-wms-state">
      <span>{`${mb} MB of ${limitText(s.tiles.limitMegabytes)} kept (${blocks})${notKeeping}, ${String(s.tiles.fetched)} fetched since start`}</span>
      {s.reason !== null && (
        <Notice severity="warning">{`The WMS does not work: ${s.reason.text} (since ${s.reason.since.replace('T', ' ').replace('Z', ' UTC')})`}</Notice>
      )}
    </div>
  );
}

/**
 * `wms.layer` (M10 F9, brief section 11 function 36): Get layers asks the **saved** server's
 * capabilities through the server part; then a drop-down of its layers, those that offer `wms.crs`
 * first and the others marked "not in <crs>". Before that, or when it fails, the value as text with
 * the reason. Below: the tiles kept and fetched, and why the source does not work.
 */
export function WmsLayerField(props: SettingsFieldProps & { readonly store: SourceStore }) {
  const { value, onChange, siblings, store } = props;
  const state = useStore(store);
  // read when the field shows, and again while it is shown: the counts and the reason change as the cameras fly
  useEffect(() => {
    store.load();
    const timer = setInterval(() => {
      store.load();
    }, SOURCE_POLL_MILLISECONDS);
    return () => {
      clearInterval(timer);
    };
  }, [store]);
  const caps = offer(state.source);
  const crs = text(siblings.crs) || 'EPSG:3006';
  const current = text(value);
  const formUrl = text(siblings.url);
  const unsaved = state.source !== null && formUrl !== '' && formUrl !== (state.source.url ?? '');
  const reason = state.error ?? state.source?.capabilitiesReason ?? null;
  let field;
  if (caps === null) {
    field = (
      <TextField
        label={LAYER_LABEL}
        hideLabel
        value={current}
        {...(reason === null ? {} : { error: reason })}
        onChange={(v) => {
          onChange(v);
        }}
      />
    );
  } else {
    // a server may write the CRS in lower case ("epsg:3006")
    const offers = (l: WmsLayer): boolean => l.crs.some((c) => c.toUpperCase() === crs.toUpperCase());
    const offering = [...caps.layers].sort((a, b) => Number(offers(b)) - Number(offers(a)));
    const options: SelectOption<string>[] = offering.map((l) => ({
      value: l.name,
      label: `${l.title === l.name ? l.name : `${l.title} (${l.name})`}${offers(l) ? '' : ` — not in ${crs}`}`,
    }));
    if (current !== '' && !caps.layers.some((l) => l.name === current)) {
      options.unshift({
        value: current,
        label: `${current} — not in the server's list`,
      });
    }
    if (current === '') options.unshift({ value: '', label: 'Choose a layer' });
    field = (
      <Select
        label={LAYER_LABEL}
        hideLabel
        value={current}
        options={options}
        onChange={(v) => {
          onChange(v);
        }}
      />
    );
  }
  return (
    <div className="fmv-wms-field">
      <div className="fmv-wms-row">
        {field}
        <Button
          onClick={() => {
            store.ask();
          }}
          disabled={state.asking || state.source?.url === null}
        >
          {state.asking ? 'Getting layers…' : 'Get layers'}
        </Button>
      </div>
      {unsaved && <Notice severity="info">Get layers asks the saved server: save the new address first.</Notice>}
      {caps !== null && reason !== null && <Notice severity="warning">{`Get layers: ${reason}`}</Notice>}
      <SourceState source={state.source} />
    </div>
  );
}

/**
 * `wms.format` (function 36): the formats the capabilities offer that `fmv` reads; the others are
 * shown greyed. Before Get layers, JPEG and PNG.
 */
export function WmsFormatField(props: SettingsFieldProps & { readonly store: SourceStore }) {
  const { value, onChange, store } = props;
  const state = useStore(store);
  const caps = offer(state.source);
  const current = text(value) || 'image/jpeg';
  const readable: readonly string[] = READABLE_FORMATS;
  const options: SelectOption<string>[] =
    caps === null
      ? READABLE_FORMATS.map((f) => ({ value: f, label: f }))
      : [
          ...READABLE_FORMATS.map((f) => ({
            value: f,
            label: caps.formats.includes(f) ? f : `${f} — not offered`,
            disabled: !caps.formats.includes(f),
          })),
          ...caps.formats
            .filter((f) => !readable.includes(f))
            .map((f) => ({
              value: f,
              label: `${f} — fmv does not read it`,
              disabled: true,
            })),
        ];
  return (
    <div className="fmv-wms-field">
      <Select
        label={FORMAT_LABEL}
        hideLabel
        value={current}
        options={options}
        onChange={(v) => {
          onChange(v);
        }}
      />
    </div>
  );
}

/** 1 GB is 1 024 MB (function 48). */
export const MB_PER_GB = 1024;

/** The smallest cache, in MB (function 48). */
export const MIN_CACHE_MB = 10;

export type CacheUnit = 'MB' | 'GB';

/** GB with at most two decimals, without trailing zeros: 1.5, 2, 1.46. */
function gbText(megabytes: number): string {
  return String(Math.round((megabytes / MB_PER_GB) * 100) / 100);
}

/**
 * How a stored size opens (function 48): in GB when it is at least 1 024 MB and two decimals of GB
 * give it back exactly (2 048 as 2 GB, 1 536 as 1.5 GB), else in MB (1 500 as 1 500 MB).
 */
export function openAs(megabytes: number): { readonly text: string; readonly unit: CacheUnit } {
  if (megabytes >= MB_PER_GB && Math.round(Number(gbText(megabytes)) * MB_PER_GB) === megabytes) {
    return { text: gbText(megabytes), unit: 'GB' };
  }
  return { text: String(megabytes), unit: 'MB' };
}

/** A limit as the field shows it: "250 MB", "2 GB" (the server's tile count says the same). */
export function limitText(megabytes: number): string {
  const o = openAs(megabytes);
  return `${o.text} ${o.unit}`;
}

/**
 * The whole MB an entry stores, or null when it is not one (function 48): in MB a whole number, in
 * GB up to two decimals (a comma as well as a point), rounded to the nearest MB; at least 10 MB.
 */
export function storedMegabytes(text: string, unit: CacheUnit): number | null {
  const t = text.trim().replace(',', '.');
  const ok = unit === 'MB' ? /^\d+$/.test(t) : /^\d+(\.\d{1,2})?$/.test(t);
  if (!ok) return null;
  const mb = unit === 'MB' ? Number(t) : Math.round(Number(t) * MB_PER_GB);
  return Number.isSafeInteger(mb) && mb >= MIN_CACHE_MB ? mb : null;
}

const UNITS: SelectOption<CacheUnit>[] = [
  { value: 'MB', label: 'MB' },
  { value: 'GB', label: 'GB' },
];

/**
 * `wms.cacheMegabytes` (M11 function 48; the owner's APK B): a number and a selector of MB or GB,
 * stored as whole MB, at least 10 and with no upper limit. Switching the unit converts the shown
 * number, so the size stays as stored; an entry under 10 MB, or not a number, shows "At least 10 MB"
 * and stores nothing. Shown whether or not the WMS fetches: the kept tiles are used either way.
 */
export function WmsCacheSizeField(props: SettingsFieldProps) {
  const { value, onChange } = props;
  const stored = typeof value === 'number' && Number.isSafeInteger(value) && value >= MIN_CACHE_MB ? value : 250;
  const [entry, setEntry] = useState(() => openAs(stored));
  const valid = storedMegabytes(entry.text, entry.unit) !== null;
  return (
    <div className="fmv-wms-field">
      <div className="fmv-wms-row">
        <TextField
          label={CACHE_SIZE_LABEL}
          hideLabel
          inputMode={entry.unit === 'MB' ? 'numeric' : 'decimal'}
          value={entry.text}
          {...(valid ? {} : { error: `At least ${String(MIN_CACHE_MB)} MB` })}
          onChange={(text) => {
            setEntry({ ...entry, text });
            const mb = storedMegabytes(text, entry.unit);
            if (mb !== null) onChange(mb);
          }}
        />
        <Select
          label={CACHE_UNIT_LABEL}
          hideLabel
          value={entry.unit}
          options={UNITS}
          onChange={(unit) => {
            const mb = storedMegabytes(entry.text, entry.unit);
            setEntry({ unit, text: mb === null ? entry.text : unit === 'GB' ? gbText(mb) : String(mb) });
          }}
        />
      </div>
    </div>
  );
}
