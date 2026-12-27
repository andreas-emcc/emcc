import { useEffect, useSyncExternalStore } from 'react';
import { Button, Notice, Select, TextField, type SelectOption, type SettingsFieldProps } from '@emc2/plugin-sdk';

/** How often a shown layer field reads the source again: the kept count and the reason change as viewsheds are made. */
export const SOURCE_POLL_MILLISECONDS = 5000;

/**
 * The control's label: the property's title in `plugin.json`. The shell shows the title above a drawn field, so the
 * control hides its own (SDK 1.10.0's `hideLabel`) and keeps it for screen readers.
 */
export const LAYER_LABEL = 'Layer';

/** One named layer of the last capabilities. */
export interface WmsLayer {
  readonly name: string;
  readonly title: string;
  readonly crs: readonly string[];
  /** Whether it offers a code of `wms.crsCodes` that the server part converts (M12, function 17). */
  readonly usable: boolean;
}

/** What `GET /wms/source` and `POST /wms/capabilities` answer (M12, function 17). */
export interface WmsSource {
  /** The saved server's address, or null. */
  readonly url: string | null;
  readonly enabled: boolean;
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
    /** The tiles kept in the plugin cache. */
    readonly count: number;
    /** The cache's bytes, as ECore counts them. */
    readonly bytes: number;
    readonly fetched: number;
    /** The cache's size setting, in MB. */
    readonly limitMegabytes: number;
    /** Why fetched tiles are not kept now, e.g. "the drive is nearly full". */
    readonly notKeeping: string | null;
  };
  /** Why the source does not work, while it does not. */
  readonly reason: { readonly text: string; readonly since: string } | null;
  /** The Monitor's line, as the server part words it. */
  readonly line: string;
  readonly checkByteOrder: boolean;
}

export interface WmsSourceState {
  readonly source: WmsSource | null;
  /** Get layers is under way. */
  readonly asking: boolean;
  /** The server part could not be asked. */
  readonly error: string | null;
}

export interface WmsSourceStore {
  readonly subscribe: (listener: () => void) => () => void;
  readonly get: () => WmsSourceState;
  readonly load: () => void;
  readonly ask: () => void;
}

/** The field's state, read once when the field shows and again after Get layers. */
export function createWmsSourceStore(serverBase: string, fetchFn: typeof fetch = (...a) => globalThis.fetch(...a)): WmsSourceStore {
  let state: WmsSourceState = { source: null, asking: false, error: null };
  const listeners = new Set<() => void>();
  const set = (next: WmsSourceState): void => {
    state = next;
    for (const l of [...listeners]) l();
  };
  const answer = async (response: Response): Promise<void> => {
    if (response.ok) {
      set({ source: (await response.json()) as WmsSource, asking: false, error: null });
    } else {
      const body = (await response.json().catch(() => null)) as { reason?: string; error?: string } | null;
      set({ ...state, asking: false, error: body?.reason ?? body?.error ?? `The server answered ${String(response.status)}` });
    }
  };
  const failed = (): void => {
    set({ ...state, asking: false, error: 'The server could not be reached' });
  };
  return {
    subscribe: (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    get: () => state,
    load: () => {
      fetchFn(`${serverBase}wms/source`).then(answer, failed);
    },
    ask: () => {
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

function text(v: unknown): string {
  return typeof v === 'string' ? v : '';
}

/** The capabilities when they are the saved server's, else null. */
function offer(source: WmsSource | null) {
  const caps = source?.capabilities ?? null;
  return caps !== null && caps.url === source?.url ? caps : null;
}

/** The kept tiles and why the source does not work (function 17): "12.3 MB of 512 MB kept (41 tiles)". */
function SourceState(props: { readonly source: WmsSource | null }) {
  const s = props.source;
  if (s === null) return null;
  const mb = (s.tiles.bytes / 1_048_576).toFixed(1);
  const tiles = `${String(s.tiles.count)} ${s.tiles.count === 1 ? 'tile' : 'tiles'}`;
  const notKeeping = s.tiles.notKeeping === null ? '' : `; not keeping tiles (${s.tiles.notKeeping})`;
  return (
    <div className="terrain-wms-state">
      <span>{`${mb} MB of ${String(s.tiles.limitMegabytes)} MB kept (${tiles})${notKeeping}, ${String(s.tiles.fetched)} fetched since start`}</span>
      {s.reason !== null && <Notice severity="warning">{`The WMS does not work: ${s.reason.text} (since ${s.reason.since.replace('T', ' ').replace('Z', ' UTC')})`}</Notice>}
      {s.checkByteOrder && <Notice severity="warning">The tiles look wrong: check the byte order.</Notice>}
    </div>
  );
}

/**
 * `wms.layer` (M12, function 17): Get layers asks the **saved** server's capabilities through the server part; then a
 * drop-down of its layers, those that offer a coordinate system the server part converts first and the others marked.
 * Before that, or when it fails, the value as text with the reason. Below: the tiles kept and fetched, and why the source
 * does not work. Without terrain's web part the shell falls back to a text field.
 */
export function WmsLayerField(props: SettingsFieldProps & { readonly store: WmsSourceStore }) {
  const { value, onChange, siblings, store } = props;
  const state = useSyncExternalStore(store.subscribe, store.get);
  // read when the field shows, and again while it is shown: the counts and the reason change as viewsheds are made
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
  const current = text(value);
  const formUrl = text(siblings['url']);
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
    const offering = [...caps.layers].sort((a, b) => Number(b.usable) - Number(a.usable));
    const options: SelectOption<string>[] = offering.map((l) => ({
      value: l.name,
      label: `${l.title === l.name ? l.name : `${l.title} (${l.name})`}${l.usable ? '' : ' — no usable CRS'}`,
    }));
    if (current !== '' && !caps.layers.some((l) => l.name === current)) {
      options.unshift({ value: current, label: `${current} — not in the server's list` });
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
    <div className="terrain-wms-field">
      <div className="terrain-wms-row">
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
