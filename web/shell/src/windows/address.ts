/**
 * SDK 1.14.0 (CR-0068 part 1; ADR-0072 point 1): a window page's address. The window it shows is in
 * the hash of `/window.html` (`#plugin=…&view=…&key=…&params=…`): a reload keeps it, and a hash is
 * never sent to the server. The parameters may reach the address, so they carry no secret (the SDK
 * says so); they are untrusted input to the view, checked here only for their form and size.
 */
import { windowKeyProblem, windowParamsProblem, type JsonObject } from '@emc2/plugin-sdk';

/** The window's title: the view's, or what it set, then "– emcc". */
export const windowTitle = (title: string): string => `${title} – emcc`;

/** The window page's path, beside the main page. */
export const WINDOW_PAGE = '/window.html';

/** The window a page shows: the plugin, its view, the key and the parameters. */
export interface WindowPlace {
  readonly plugin: string;
  readonly viewId: string;
  readonly key: string;
  readonly params: JsonObject;
  /** The window's title until the view sets its own (`WindowOpenOptions.title`); absent: the view's. */
  readonly title?: string;
}

const PLUGIN_ID = /^[a-z][a-z0-9]*(-[a-z0-9]+)*$/;
const VIEW_ID = /^[a-z][a-z0-9]*(-[a-z0-9]+)*$/;

/** The address of `place`'s window page, relative to the origin. */
export function windowAddress(place: WindowPlace): string {
  const hash = new URLSearchParams({ plugin: place.plugin, view: place.viewId, key: place.key, params: JSON.stringify(place.params),
    ...(place.title === undefined ? {} : { title: place.title }) });
  return `${WINDOW_PAGE}#${hash.toString()}`;
}

/** The window an address's hash names, or why it names none. */
export function placeOf(hash: string): WindowPlace | { readonly problem: string } {
  const fields = new URLSearchParams(hash.startsWith('#') ? hash.slice(1) : hash);
  const plugin = fields.get('plugin') ?? '';
  const viewId = fields.get('view') ?? '';
  const key = fields.get('key') ?? '';
  if (!PLUGIN_ID.test(plugin) || plugin.length > 64) return { problem: 'it names no plugin' };
  if (!VIEW_ID.test(viewId) || viewId.length > 32) return { problem: 'it names no window view' };
  const keyProblem = windowKeyProblem(key);
  if (keyProblem !== null) return { problem: keyProblem };
  let params: unknown;
  try {
    params = JSON.parse(fields.get('params') ?? '{}');
  } catch {
    return { problem: 'its parameters are not JSON' };
  }
  if (params === null || typeof params !== 'object' || Array.isArray(params)) return { problem: 'window parameters are a JSON object' };
  const paramsProblem = windowParamsProblem(params as JsonObject);
  if (paramsProblem !== null) return { problem: paramsProblem };
  const title = fields.get('title');
  return { plugin, viewId, key, params: params as JsonObject, ...(title !== null && title.length >= 1 && title.length <= 64 ? { title } : {}) };
}
