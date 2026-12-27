/**
 * SDK 1.14.0 (CR-0068 part 1; ADR-0072 points 1 and 2): windows of a plugin's own views. The shell
 * serves a page that shows one view of one plugin, without the map, with its own live connection
 * and the same login. A plugin registers its views, opens windows of them by key, and talks
 * between its windows over a channel in the user's browser.
 *
 * @example
 * ctx.windows?.addView({ id: 'wall', title: 'FMV wall', component: Wall });
 * const result = await ctx.windows?.open('wall', { key: 'wall', width: 1280, height: 720 });
 * if (result === 'blocked') ctx.notify({ severity: 'warning', message: 'Allow pop-ups for emcc.' });
 */
import type { ComponentType } from 'react';
import type { Unsubscribe } from './events.ts';
import type { JsonObject, JsonValue } from './model.ts';
import { jsonBytes } from './workspace.ts';

/** The most bytes of a window's parameters, as compact UTF-8 JSON. */
export const WINDOW_PARAMS_MAX = 4_096;

/** The most bytes of one channel message, as compact UTF-8 JSON. */
export const WINDOW_MESSAGE_MAX = 65_536;

/** A browser window's size the first time it opens, in CSS pixels, unless `open` gives one (not `FloatingWindow`'s `WINDOW_DEFAULT_SIZE`). */
export const WINDOW_OPEN_SIZE: { readonly width: number; readonly height: number } = Object.freeze({ width: 960, height: 600 });

/**
 * A plugin's windows (`ctx.windows`). Optional until the 1.14.0 freeze, required from it.
 *
 * **Untrusted input:** a window's parameters and the channel's messages are input to the view, like
 * a URL's query: the view checks them. A host, a path or a user is never taken from them (ADR-0030),
 * and the parameters may reach the window's address, so they carry no secret.
 */
export interface Windows {
  /**
   * Registers one of the plugin's own window views while it activates, as `addPanel` does, in the
   * main page and in a window page alike. Throws for a bad or repeated id ({@link windowViewProblem}).
   */
  addView(view: WindowView): Unsubscribe;
  /**
   * Opens a window of one of the plugin's **own** views (there is no argument for another plugin's).
   * `'opened'`: a new window. `'focused'`: a window with this key was open, wherever it was opened
   * from, and is brought to the front with its parameters unchanged. `'blocked'`: the browser
   * blocked the pop-up; show it ("Allow pop-ups for emcc"), it is not an error. Throws for an
   * unknown `viewId`, a bad `key` ({@link windowKeyProblem}) or parameters over
   * {@link WINDOW_PARAMS_MAX} bytes. `width` and `height` are used the first time only; after that
   * the shell restores the size and position it kept for this plugin and key in this browser.
   */
  open(viewId: string, options: WindowOpenOptions): Promise<WindowOpenResult>;
  /** The window this page shows: its view, key and parameters; `null` in the main page. */
  readonly current: WindowInfo | null;
  /**
   * Sends `message` to the plugin's other pages in the same browser and origin (the main page and
   * its windows, not the sender). Throws for a message over {@link WINDOW_MESSAGE_MAX} bytes.
   */
  post(message: JsonValue): void;
  /** Gets each message from the plugin's other pages, with the sending window's key, or `null` for the main page. */
  onMessage(listener: (message: JsonValue, from: { readonly key: string | null }) => void): Unsubscribe;
}

/** One of a plugin's window views. */
export interface WindowView {
  /** `^[a-z][a-z0-9]*(-[a-z0-9]+)*$`, at most 32 characters, once per plugin. */
  readonly id: string;
  /** 1 to 64 characters; the window's title is `<title> – emcc` until the view sets its own. */
  readonly title: string;
  readonly component: ComponentType<WindowViewProps>;
}

/** What the shell gives a window view. */
export interface WindowViewProps {
  /** The window's parameters, untrusted: check them. */
  readonly params: JsonObject;
  readonly windowKey: string;
  /** Sets the window's title (`<title> – emcc`). */
  setTitle(title: string): void;
}

export interface WindowOpenOptions {
  /** 1 to 64 letters, digits, `.`, `_` or `-`, e.g. `wall` or `video-<link id>`: one window per key. */
  readonly key: string;
  /** At most {@link WINDOW_PARAMS_MAX} bytes as compact UTF-8 JSON; default `{}`. */
  readonly params?: JsonObject;
  /** The window's title until the view sets its own; default the view's. */
  readonly title?: string;
  /** CSS pixels, the first time only; default {@link WINDOW_OPEN_SIZE}. */
  readonly width?: number;
  readonly height?: number;
}

export type WindowOpenResult = 'opened' | 'focused' | 'blocked';

/** The window a page shows (`Windows.current`). */
export interface WindowInfo {
  readonly viewId: string;
  readonly key: string;
  readonly params: JsonObject;
}

const VIEW_ID = /^[a-z][a-z0-9]*(-[a-z0-9]+)*$/;
const KEY = /^[A-Za-z0-9._-]{1,64}$/;

/**
 * Why `view` cannot be registered, or `null`: its id's pattern and length, its title's length, and
 * an id already in `taken`. The shell and the test kit check the same.
 *
 * @example
 * windowViewProblem({ id: 'Wall', title: 'FMV wall', component: Wall }, new Set()); // 'the view id "Wall" …'
 */
export function windowViewProblem(view: WindowView, taken: ReadonlySet<string>): string | null {
  if (typeof view.id !== 'string' || view.id.length > 32 || !VIEW_ID.test(view.id)) {
    return `the view id "${String(view.id)}" is not lowercase words joined by hyphens, at most 32 characters`;
  }
  if (typeof view.title !== 'string' || view.title.length < 1 || view.title.length > 64) return `the view ${view.id} needs a title of 1 to 64 characters`;
  if (taken.has(view.id)) return `the view ${view.id} is registered already`;
  return null;
}

/** Why `key` is not a window key (1 to 64 letters, digits, `.`, `_` or `-`), or `null`. */
export function windowKeyProblem(key: string): string | null {
  return typeof key === 'string' && KEY.test(key) ? null : `the window key "${String(key)}" is not 1 to 64 letters, digits, ".", "_" or "-"`;
}

/** Why `params` cannot be a window's parameters (not an object, or over {@link WINDOW_PARAMS_MAX} bytes), or `null`. */
export function windowParamsProblem(params: JsonObject): string | null {
  if (params === null || typeof params !== 'object' || Array.isArray(params)) return 'window parameters are a JSON object';
  const bytes = jsonBytes(params);
  return bytes > WINDOW_PARAMS_MAX ? `window parameters of ${bytes} bytes, more than ${WINDOW_PARAMS_MAX}` : null;
}

/** Why `message` cannot be posted (over {@link WINDOW_MESSAGE_MAX} bytes), or `null`. */
export function windowMessageProblem(message: JsonValue): string | null {
  const bytes = jsonBytes(message);
  return bytes > WINDOW_MESSAGE_MAX ? `a window message of ${bytes} bytes, more than ${WINDOW_MESSAGE_MAX}` : null;
}
