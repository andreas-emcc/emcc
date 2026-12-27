/**
 * SDK 1.14.0 (CR-0068 part 1; ADR-0072 point 1): what a window page shows. One plugin's one view,
 * alone: no map, panes or workspace, with the look. What the plugin draws for the main page (panels,
 * control panels, top bar items, overlays, the map view, settings panels and fields) is accepted by the
 * store and not shown here. When the login ends the window says so and stops the view.
 */
import { useEffect, useState, useSyncExternalStore } from 'react';
import type { ShellStore } from '../ui/store.ts';
import { ErrorBoundary } from '../ui/ErrorBoundary.tsx';
import { windowTitle, type WindowPlace } from './address.ts';
import type { WindowHost } from './host.ts';

export function WindowPage({ store, host, place, ready }: {
  readonly store: ShellStore;
  readonly host: WindowHost;
  readonly place: WindowPlace;
  /** True once every web part of the window has been loaded or refused. */
  readonly ready: boolean;
}) {
  const view = useSyncExternalStore(store.subscribe, store.getView);
  const shown = useSyncExternalStore(host.subscribe, () => host.view(place.plugin, place.viewId));
  const [title, setTitle] = useState<string | null>(null);
  const viewTitle = title ?? place.title ?? shown?.title ?? null;
  useEffect(() => {
    if (viewTitle !== null) document.title = windowTitle(viewTitle);
  }, [viewTitle]);

  if (view.fatal !== null) return <main className="window-page"><p role="alert" className="settings-refused">{view.fatal}</p></main>;
  if (view.live === 'logged-out') {
    return (
      <main className="window-page">
        <h1 className="window-page-state">Logged out</h1>
        <p>Your login has ended. Log in again in emcc&apos;s main window, then open this window again.</p>
      </main>
    );
  }
  if (shown === null) {
    const row = view.plugins.find((p) => p.id === place.plugin);
    const why = row === undefined ? null
      : row.load === 'failed' || row.load === 'refused' ? `${row.name}'s web part ${row.load === 'failed' ? 'failed' : 'was refused'}: ${row.loadDetail}`
        : !row.server.active ? `${row.name} is not running on the server: ${row.server.detail}` : null;
    return (
      <main className="window-page">
        {why !== null ? <p role="alert" className="settings-refused">{why}</p>
          : ready ? <p role="alert" className="settings-refused">{row === undefined ? `There is no plugin ${place.plugin} here.` : `${row.name} has no window ${place.viewId}.`}</p>
            : <p className="muted">Opening the window…</p>}
      </main>
    );
  }
  const Component = shown.component;
  return (
    <main className="window-page">
      <ErrorBoundary name={shown.title} onError={(error) => {
        store.observe(place.plugin, { state: 'DEGRADED', detail: `its window ${place.viewId} failed: ${error.message}` });
      }}>
        <Component params={place.params} windowKey={place.key} setTitle={(t) => { setTitle(t); }} />
      </ErrorBoundary>
    </main>
  );
}

/** A window page whose address names no window. */
export function NoWindow({ problem }: { readonly problem: string }) {
  return (
    <main className="window-page">
      <p role="alert" className="settings-refused">{`This address is not one of emcc's windows: ${problem}.`}</p>
    </main>
  );
}

/** The window page, told when its web parts are loaded. */
export function WindowRoot({ store, host, place, ready }: { readonly store: ShellStore; readonly host: WindowHost; readonly place: WindowPlace; readonly ready: Promise<void> }) {
  const [loaded, setLoaded] = useState(false);
  useEffect(() => {
    let open = true;
    void ready.then(() => { if (open) setLoaded(true); });
    return () => { open = false; };
  }, [ready]);
  return <WindowPage store={store} host={host} place={place} ready={loaded} />;
}
