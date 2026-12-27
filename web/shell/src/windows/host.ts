/**
 * SDK 1.14.0 (CR-0068 part 1; ADR-0072 points 1, 2 and 5): the shell's side of `ctx.windows`, in the
 * main page and in a window page alike.
 *
 * - **Views:** each plugin's registered window views, which a window page renders.
 * - **Opening:** `open` first asks the shell's channel whether a window of this plugin and key is open
 *   in this browser, whatever page opened it (an earlier load included), and waits {@link ASK_MS} for an
 *   answer. An open one is asked to come to the front (as far as the browser lets a page raise itself)
 *   and the answer is `'focused'`, its parameters unchanged. Otherwise `window.open` opens the window
 *   page under a name per plugin and key: `null` is `'blocked'`, anything else `'opened'`.
 * - **The channel:** one `BroadcastChannel` per plugin, same origin and browser only, which never
 *   delivers to its sender. A message is checked for its size before it goes, and arrives with the
 *   sending window's key (`null` for the main page). What arrives is untrusted: the form is checked,
 *   the content is the view's to check (ADR-0072 point 2).
 * - **Kept places** (point 5): a window page keeps its size and position per browser under
 *   `emc2.window.<plugin>.<key>` in `localStorage`; the next `open` of that key uses them.
 */
import {
  WINDOW_OPEN_SIZE, windowKeyProblem, windowMessageProblem, windowParamsProblem, windowViewProblem,
  type JsonObject, type JsonValue, type Unsubscribe, type WindowInfo, type WindowOpenOptions, type WindowOpenResult, type WindowView, type Windows,
} from '@emc2/plugin-sdk';
import { windowAddress, type WindowPlace } from './address.ts';

/** How far left of or above the screen a kept window may be: farther is a minimised window's place, not kept. */
export const MAX_OFF_SCREEN = 10_000;

/** A window's first size, from the plugin's width and height: whole CSS pixels from 200 to 10 000, else the default. */
export function openSize(value: unknown, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) ? Math.min(10_000, Math.max(200, Math.round(value))) : fallback;
}

/** The browser window's name: a colon, which neither a plugin id nor a key has, keeps every plugin's and key's apart. */
export const windowName = (plugin: string, key: string): string => `emc2-window:${plugin}:${key}`;

/** How long `open` waits for an open window of the key to answer. */
export const ASK_MS = 250;

/** The shell's own channel: which windows are open, and asking one to come to the front. */
export const SHELL_CHANNEL = 'emc2-windows';

/** The plugin's channel between its pages. */
export const pluginChannel = (plugin: string): string => `emc2-window:${plugin}`;

/** The `localStorage` key of a window's kept size and position. */
export const placeKey = (plugin: string, key: string): string => `emc2.window.${plugin}.${key}`;

/** A browser window's size and position, CSS pixels. */
export interface WindowBox { readonly width: number; readonly height: number; readonly left?: number; readonly top?: number }

/** What the host needs of a `BroadcastChannel`. */
export interface ChannelLike {
  postMessage(message: unknown): void;
  addEventListener(type: 'message', listener: (event: { readonly data: unknown }) => void): void;
  removeEventListener(type: 'message', listener: (event: { readonly data: unknown }) => void): void;
  close(): void;
}

export interface WindowHostOptions {
  /** The window this page shows; `null` in the main page. */
  readonly current: WindowPlace | null;
  readonly openWindow?: (url: string, name: string, features: string) => unknown;
  readonly channel?: (name: string) => ChannelLike;
  readonly storage?: Pick<Storage, 'getItem' | 'setItem'> | null;
  /** Brings this page's window to the front, when another page asks. */
  readonly focus?: () => void;
  readonly askMs?: number;
}

type Listener = () => void;

/** Shell messages on {@link SHELL_CHANNEL}. */
type ShellMessage =
  | { readonly type: 'who'; readonly plugin: string; readonly key: string; readonly ask: string }
  | { readonly type: 'here'; readonly ask: string }
  | { readonly type: 'focus'; readonly plugin: string; readonly key: string };

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

/** Whether a window `window.open` gave is closed (anything without `closed` counts as closed). */
const isClosed = (w: unknown): boolean => !isRecord(w) || w['closed'] !== false;

/** Asks a window `window.open` gave to come to the front, as far as the browser lets it. */
function focusWindow(w: unknown): void {
  try {
    if (isRecord(w) && typeof w['focus'] === 'function') (w['focus'] as () => void)();
  } catch {
    // a browser may refuse
  }
}

export class WindowHost {
  readonly current: WindowPlace | null;
  private readonly openWindow: (url: string, name: string, features: string) => unknown;
  private readonly makeChannel: (name: string) => ChannelLike;
  private readonly storage: Pick<Storage, 'getItem' | 'setItem'> | null;
  private readonly askMs: number;
  private readonly views = new Map<string, Map<string, WindowView>>();
  private readonly listeners = new Set<Listener>();
  private readonly channels = new Map<string, ChannelLike>();
  private shell: ChannelLike | null = null;
  /** The windows this page opened, by name: one that is not closed counts as open, before its page can answer. */
  private readonly opened = new Map<string, unknown>();
  private asks = 0;

  constructor(options: WindowHostOptions) {
    this.current = options.current;
    this.openWindow = options.openWindow ?? ((url, name, features) => window.open(url, name, features));
    this.makeChannel = options.channel ?? ((name) => new BroadcastChannel(name));
    this.storage = options.storage === undefined ? (typeof localStorage === 'undefined' ? null : localStorage) : options.storage;
    this.askMs = options.askMs ?? ASK_MS;
    const here = options.current;
    if (here !== null) {
      // A window page answers for its own plugin and key, and comes to the front when asked.
      const focus = options.focus ?? (() => { window.focus(); });
      this.shellChannel().addEventListener('message', (event) => {
        const m = event.data;
        if (!isRecord(m) || m['plugin'] !== here.plugin || m['key'] !== here.key) return;
        if (m['type'] === 'who' && typeof m['ask'] === 'string') this.shellChannel().postMessage({ type: 'here', ask: m['ask'] } satisfies ShellMessage);
        else if (m['type'] === 'focus') focus();
      });
    }
  }

  /** The view a window page shows, once its plugin has registered it; `null` until then. */
  view(plugin: string, viewId: string): WindowView | null {
    return this.views.get(plugin)?.get(viewId) ?? null;
  }

  /** Called when a view is added or removed. */
  readonly subscribe = (listener: Listener): Unsubscribe => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  /** Keeps this window page's size and position for its plugin and key (point 5). */
  keepPlace(box: WindowBox): void {
    const here = this.current;
    if (here === null || this.storage === null) return;
    const placed = (v: number | undefined) => v !== undefined && Number.isFinite(v) && v >= -MAX_OFF_SCREEN;
    const kept: WindowBox = placed(box.left) && placed(box.top) ? box : { width: box.width, height: box.height };
    try {
      this.storage.setItem(placeKey(here.plugin, here.key), JSON.stringify(kept));
    } catch {
      // storage full or refused: the next window opens at its own size
    }
  }

  /** The size and position kept for a plugin's key, if any. */
  keptPlace(plugin: string, key: string): WindowBox | null {
    let text: string | null;
    try {
      text = this.storage?.getItem(placeKey(plugin, key)) ?? null;
    } catch {
      return null;
    }
    if (text === null) return null;
    try {
      const box: unknown = JSON.parse(text);
      if (!isRecord(box)) return null;
      const n = (v: unknown, least: number) => (typeof v === 'number' && Number.isFinite(v) && v >= least ? Math.round(v) : undefined);
      const width = n(box['width'], 100);
      const height = n(box['height'], 100);
      if (width === undefined || height === undefined) return null;
      // a minimised window on Windows reports about -32000: such a place is not kept (the review's F1)
      const left = n(box['left'], -MAX_OFF_SCREEN);
      const top = n(box['top'], -MAX_OFF_SCREEN);
      return { width, height, ...(left === undefined ? {} : { left }), ...(top === undefined ? {} : { top }) };
    } catch {
      return null;
    }
  }

  /** The plugin's `ctx.windows`; the hooks are its context's (fencing, CDA review B2; guarded listeners). */
  forPlugin(plugin: string, hooks: {
    readonly track: (u: Unsubscribe) => Unsubscribe;
    readonly ignored: (what: string) => boolean;
    /** Runs plugin code; what it throws is reported, never passed on. */
    readonly run: (what: string, code: () => void) => void;
  }): Windows {
    const here = this.current;
    const current: WindowInfo | null = here !== null && here.plugin === plugin
      ? Object.freeze({ viewId: here.viewId, key: here.key, params: here.params })
      : null;
    const fromKey = here !== null && here.plugin === plugin ? here.key : null;
    return {
      current,
      addView: (view: WindowView): Unsubscribe => {
        if (hooks.ignored(`window view ${view.id}`)) return () => undefined;
        const own = this.views.get(plugin) ?? new Map<string, WindowView>();
        const problem = windowViewProblem(view, new Set(own.keys()));
        if (problem !== null) throw new TypeError(problem);
        if (typeof view.component !== 'function') throw new TypeError(`the view ${view.id} needs a React component`);
        own.set(view.id, view);
        this.views.set(plugin, own);
        this.changed();
        return hooks.track(() => {
          if (own.get(view.id) === view) {
            own.delete(view.id);
            this.changed();
          }
        });
      },
      open: (viewId: string, options: WindowOpenOptions): Promise<WindowOpenResult> => {
        const view = this.views.get(plugin)?.get(viewId);
        if (view === undefined) throw new TypeError(`${plugin} has no window view ${viewId}`);
        const keyProblem = windowKeyProblem(options.key);
        if (keyProblem !== null) throw new TypeError(keyProblem);
        const params = options.params ?? {};
        const paramsProblem = windowParamsProblem(params);
        if (paramsProblem !== null) throw new TypeError(paramsProblem);
        if (hooks.ignored(`opening window ${options.key}`)) return Promise.resolve('blocked');
        return this.open(plugin, viewId, options, params);
      },
      post: (message: JsonValue): void => {
        const problem = windowMessageProblem(message);
        if (problem !== null) throw new TypeError(problem);
        if (hooks.ignored('a window message')) return;
        this.pluginChannel(plugin).postMessage({ message, from: fromKey });
      },
      onMessage: (listener): Unsubscribe => {
        if (hooks.ignored('a window message listener')) return () => undefined;
        const channel = this.pluginChannel(plugin);
        const onEvent = (event: { readonly data: unknown }) => {
          const m = event.data;
          if (!isRecord(m) || !('message' in m) || !(m['from'] === null || typeof m['from'] === 'string')) return;
          const from = Object.freeze({ key: m['from'] });
          hooks.run('window message', () => { listener(m['message'] as JsonValue, from); });
        };
        channel.addEventListener('message', onEvent);
        return hooks.track(() => { channel.removeEventListener('message', onEvent); });
      },
    };
  }

  /** Closes the channels (the page is going). */
  close(): void {
    this.channels.forEach((c) => { c.close(); });
    this.channels.clear();
    this.shell?.close();
    this.shell = null;
  }

  private async open(plugin: string, viewId: string, options: WindowOpenOptions, params: JsonObject): Promise<WindowOpenResult> {
    const here = this.current;
    if (here !== null && here.plugin === plugin && here.key === options.key) { // this very window (the review's F5)
      return 'focused';
    }
    // A window this page opened that is not closed, also one still loading, before it can answer (the review's F5)
    const mine = this.opened.get(windowName(plugin, options.key));
    if (mine !== undefined && !isClosed(mine)) {
      this.shellChannel().postMessage({ type: 'focus', plugin, key: options.key } satisfies ShellMessage);
      focusWindow(mine);
      return 'focused';
    }
    if (await this.isOpen(plugin, options.key)) {
      this.shellChannel().postMessage({ type: 'focus', plugin, key: options.key } satisfies ShellMessage);
      return 'focused';
    }
    const kept = this.keptPlace(plugin, options.key);
    const box: WindowBox = kept ?? { width: openSize(options.width, WINDOW_OPEN_SIZE.width), height: openSize(options.height, WINDOW_OPEN_SIZE.height) };
    const features = [`popup`, `width=${String(box.width)}`, `height=${String(box.height)}`,
      ...(box.left === undefined ? [] : [`left=${String(box.left)}`]), ...(box.top === undefined ? [] : [`top=${String(box.top)}`])].join(',');
    const title = typeof options.title === 'string' && options.title.length >= 1 && options.title.length <= 64 ? options.title : undefined;
    const url = windowAddress({ plugin, viewId, key: options.key, params, ...(title === undefined ? {} : { title }) });
    const name = windowName(plugin, options.key);
    const opened = this.openWindow(url, name, features);
    if (opened === null || opened === undefined) return 'blocked';
    this.opened.set(name, opened);
    return 'opened';
  }

  /** Whether a window page of the plugin and key answers on the shell's channel within {@link askMs}. */
  private isOpen(plugin: string, key: string): Promise<boolean> {
    const channel = this.shellChannel();
    const ask = `${String(Date.now())}-${String(++this.asks)}-${Math.random().toString(36).slice(2)}`;
    return new Promise((resolve) => {
      const onEvent = (event: { readonly data: unknown }) => {
        const m = event.data;
        if (isRecord(m) && m['type'] === 'here' && m['ask'] === ask) finish(true);
      };
      const timer = setTimeout(() => { finish(false); }, this.askMs);
      const finish = (open: boolean) => {
        clearTimeout(timer);
        channel.removeEventListener('message', onEvent);
        resolve(open);
      };
      channel.addEventListener('message', onEvent);
      channel.postMessage({ type: 'who', plugin, key, ask } satisfies ShellMessage);
    });
  }

  private shellChannel(): ChannelLike {
    this.shell ??= this.makeChannel(SHELL_CHANNEL);
    return this.shell;
  }

  private pluginChannel(plugin: string): ChannelLike {
    let channel = this.channels.get(plugin);
    if (channel === undefined) {
      channel = this.makeChannel(pluginChannel(plugin));
      this.channels.set(plugin, channel);
    }
    return channel;
  }

  private changed(): void {
    this.listeners.forEach((l) => { l(); });
  }
}
