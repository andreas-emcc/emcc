/**
 * SDK 1.14.0 (CR-0068 part 1; ADR-0072 point 1): starts a window page. Like the main page it reads
 * the plugin list and the configuration, keeps the login alive and opens its own live connection (a
 * second tab, by the same session cookie: no new login path, no token in the address); unlike it, it
 * loads only the window's plugin with the plugins it depends on and the providers of the keys it
 * requires ({@link windowEntries}), and shows that plugin's one view ({@link WindowPage}). The
 * workspace is View's; the user's look is read from their setup, which this page never writes.
 */
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { MAP_VIEW, VIEW_WORKSPACE, type DataType, type DeclaredField, type FieldSet, type SecurityLabel, type WorkspaceInfo } from '@emc2/plugin-sdk';
import { LiveConnection, type SocketLike } from '../live/connection.ts';
import { deepFreeze } from '../live/picture.ts';
import { liveUrl } from '../live/protocol.ts';
import { LiveSubscriptions } from '../live/subscriptions.ts';
import { DisplayState } from '../display/state.ts';
import { loadPlugins, type LoaderOptions } from '../plugins/loader.ts';
import { windowEntries, type PluginEntry } from '../plugins/plan.ts';
import { symbolPalettesOf } from '../plugins/palettes.ts';
import { SharedState, type RelationKindJson } from '../plugins/shared.ts';
import { userDocumentsOf } from '../plugins/userDocuments.ts';
import { CURRENT, readSetup } from '../setups/setups.ts';
import { lookOrBuiltIn, ShellTheme } from '../ui/theme.ts';
import { ShellStore, type LoginInfo } from '../ui/store.ts';
import { webUser, type ConfigUser } from '../user.ts';
import type { ClassificationOrders } from '../layers/classification.ts';
import { placeOf } from './address.ts';
import { WindowHost, type WindowBox, type WindowHostOptions } from './host.ts';
import { NoWindow, WindowRoot } from './WindowPage.tsx';

/** `GET /api/config`'s parts a window page uses (server/app ConfigController). */
interface WindowConfig {
  readonly defaultLabel: SecurityLabel;
  readonly loginMode: LoginInfo['mode'];
  readonly user: ConfigUser;
  readonly dataTypes?: readonly DataType[];
  readonly classificationOrders?: ClassificationOrders;
  readonly defaultLook?: string;
  readonly declaredFields?: readonly DeclaredField[];
  readonly workspaces?: readonly WorkspaceInfo[];
  readonly fieldSets?: readonly FieldSet[];
  readonly relationKinds?: readonly RelationKindJson[];
}

export interface WindowBootOptions {
  readonly rootElement: HTMLElement;
  /** The page's address hash, which names the window. */
  readonly hash?: string;
  readonly fetch?: typeof fetch;
  readonly createSocket?: (url: string) => SocketLike;
  readonly location?: { readonly protocol: string; readonly host: string };
  readonly importModule?: LoaderOptions['importModule'];
  readonly loadStyle?: LoaderOptions['loadStyle'];
  readonly keepAliveMs?: number;
  readonly windows?: Omit<WindowHostOptions, 'current'>;
}

export interface WindowShell {
  readonly store: ShellStore;
  readonly connection: LiveConnection | null;
  readonly host: WindowHost | null;
  /** Settles when the window's web parts have been loaded or refused. */
  readonly ready: Promise<void>;
}

const FETCH_TIMEOUT_MS = 10_000;
const KEEP_ALIVE_MS = 60_000;
/** How long after a resize or a move the window's size and position are kept. */
const KEEP_PLACE_MS = 500;

class HttpError extends Error {
  constructor(readonly path: string, readonly status: number) {
    super(`${path}: HTTP ${String(status)}`);
  }
}

export function bootWindow(options: WindowBootOptions): WindowShell {
  const store = new ShellStore();
  const place = placeOf(options.hash ?? window.location.hash);
  const root = createRoot(options.rootElement);
  if ('problem' in place) {
    root.render(<StrictMode><NoWindow problem={place.problem} /></StrictMode>);
    return { store, connection: null, host: null, ready: Promise.resolve() };
  }
  const theme = new ShellTheme({ store });
  const shared = new SharedState();
  const host = new WindowHost({ current: place, ...(options.windows ?? {}) });
  const connection = new LiveConnection({
    url: liveUrl(options.location ?? window.location),
    createSocket: options.createSocket ?? ((url) => new WebSocket(url)),
    onState: (state) => { store.setLive(state); },
    onDataTypes: (dataTypes) => { shared.dataTypesChanged(dataTypes); },
    onSettings: (pluginId, values) => { shared.settingsChanged(pluginId, values); },
    onDisplay: () => { void display?.load(); },
    onLabeling: () => undefined,
  });
  let display: DisplayState | null = null;
  const doFetch = options.fetch ?? fetch;

  const ready = (async () => {
    const getJson = async <T,>(path: string): Promise<T> => {
      const response = await doFetch(path, { signal: AbortSignal.timeout(FETCH_TIMEOUT_MS) });
      if (!response.ok) throw new HttpError(path, response.status);
      return (await response.json()) as T;
    };
    let plugins: PluginEntry[];
    let config: WindowConfig;
    try {
      [plugins, config] = await Promise.all([getJson<PluginEntry[]>('/api/plugins'), getJson<WindowConfig>('/api/config')]);
    } catch (error) {
      if (error instanceof HttpError && error.status === 401) {
        connection.loggedOut();
        return;
      }
      store.setFatal(`This window could not be opened (${error instanceof Error ? error.message : String(error)}). Reload it when the server is running.`);
      return;
    }
    store.setInstallationLook(lookOrBuiltIn(config.defaultLook));
    store.setLogin({ mode: config.loginMode, user: config.user });
    if (config.loginMode === 'oidc') keepAlive();
    // The user's look, from their setup: read only, never written by a window page
    void userDocumentsOf('core', options.fetch).get(CURRENT).then((value) => {
      const setup = readSetup(value);
      if (setup?.look != null) store.setLook(setup.look);
    }, () => undefined);
    store.setWorkspaces(config.workspaces ?? []);
    shared.initialDataTypes(config.dataTypes ?? []);
    shared.initialDeclaredFields(config.declaredFields ?? []);
    shared.initialSetsAndKinds(config.fieldSets ?? [], config.relationKinds ?? []);
    const shownDisplay = new DisplayState({
      relationKinds: shared.relationKinds,
      ...(options.fetch === undefined ? {} : { fetch: options.fetch }),
      onProblem: () => undefined,
    });
    display = shownDisplay;
    void shownDisplay.load();
    // View, by its id (the review's F7)
    const view = store.getView().workspaces.find((w) => w.id === VIEW_WORKSPACE);
    const workspace = { current: view ?? { id: VIEW_WORKSPACE, name: 'View', order: -2147483648 }, onChange: () => () => undefined };
    await loadPlugins(windowEntries(plugins, place.plugin), {
      store,
      environment: {
        changes: connection, objects: connection, defaultLabel: deepFreeze(config.defaultLabel), user: webUser(config.user), shared,
        display: shownDisplay, classifications: deepFreeze(config.classificationOrders ?? {}), symbolPalettes: symbolPalettesOf(plugins),
        theme, workspace, windows: host,
      },
      live: (registry) => {
        const live = new LiveSubscriptions(connection, () => registry.get(MAP_VIEW));
        void live.follow(workspace.current.id);
        return live;
      },
      ...(options.importModule === undefined ? {} : { importModule: options.importModule }),
      ...(options.loadStyle === undefined ? {} : { loadStyle: options.loadStyle }),
    });
  })();

  /** With login: keeps the session alive, and a 401 ends this window's view, as in the main page (ADR-0022). */
  function keepAlive(): void {
    const timer = setInterval(() => {
      doFetch('/api/session', { signal: AbortSignal.timeout(FETCH_TIMEOUT_MS) }).then((response) => {
        if (response.status === 401) {
          clearInterval(timer);
          connection.loggedOut();
        }
      }, () => undefined);
    }, options.keepAliveMs ?? KEEP_ALIVE_MS);
  }

  root.render(<StrictMode><WindowRoot store={store} host={host} place={place} ready={ready} /></StrictMode>);
  connection.start();
  keepPlace(host);
  return { store, connection, host, ready };
}

/** Keeps the window's size and position per browser (ADR-0072 point 5): after a resize, and when it is put away or closed. */
function keepPlace(host: WindowHost): void {
  // A hidden (e.g. minimised) window keeps its size only: its position is not where it shows (the review's F1)
  const box = () => (document.visibilityState === 'hidden' ? { width: window.innerWidth, height: window.innerHeight }
    : { width: window.innerWidth, height: window.innerHeight, left: window.screenX, top: window.screenY });
  let timer: ReturnType<typeof setTimeout> | null = null;
  const soon = () => {
    if (timer !== null) clearTimeout(timer);
    timer = setTimeout(() => { host.keepPlace(box()); }, KEEP_PLACE_MS);
  };
  window.addEventListener('resize', soon);
  // A move fires no event: the place is kept when the window is put away or closed
  let shownPlace: WindowBox | null = null;
  document.addEventListener('visibilitychange', () => {
    if (document.visibilityState === 'hidden') host.keepPlace(shownPlace ?? box()); // its last place while shown
  });
  window.addEventListener('resize', () => { if (document.visibilityState === 'visible') shownPlace = box(); });
  window.addEventListener('pagehide', () => {
    host.keepPlace(box());
    host.close(); // the channels go with the page (the review's F8)
  });
}
