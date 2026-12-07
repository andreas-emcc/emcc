import { EVERY_WORKSPACE, IconButton, Popover, topBarItemAppearsIn } from '@emc2/plugin-sdk';
import { Menu as MenuIcon } from 'lucide-react';
import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { createPortal } from 'react-dom';
import { SetupsControl } from '../setups/SetupsControl.tsx';
import type { Setups } from '../setups/setups.ts';
import { Clock } from './Clock.tsx';
import { LookControl } from './LookControl.tsx';
import { hasTemporalPlugin } from '../time/label.ts';
import { TimeControl } from '../time/TimeControl.tsx';
import { HelpMenu } from './HelpMenu.tsx';
import { Logo } from './Logo.tsx';
import { useNarrow } from './narrow.ts';
import { ErrorBoundary } from './ErrorBoundary.tsx';
import { logOut } from './logout.ts';
import type { LoginInfo, ShellStore, ShellView, TopBarEntry } from './store.ts';
import { hashOf, panelId, SETTINGS, shownTab, tabId, tabLabel, tabsFor, VIEW, workspaceOfTab, type Tab } from './tabs.ts';

export { NARROW_QUERY } from './narrow.ts';

/**
 * The top bar (ADR-0031 point 1): the logo (`Logo.tsx`) and the view tabs on the left; on the right the plugins' items
 * (`ui.addTopBarItem`, each at most 12 rem wide), the clock, and who works here with logout, or
 * the "No login" mark (ADR-0022). The look control (`LookControl.tsx`, ADR-0034) and the setups
 * control (`setups/SetupsControl.tsx`) come before the clock. The help menu (`HelpMenu.tsx`, M9 RC2) is last.
 *
 * SDK 1.6.0 (T-152; CR-0041 part F): a plugin's item shows only in its workspaces
 * (`topBarItemAppearsIn`); one without a list shows everywhere, as before. On the Settings and
 * Monitor tabs, which are no workspace, only the items of every workspace show.
 *
 * The tabs follow the WAI-ARIA tabs pattern: one tab stop (the selected tab), the arrow keys move
 * between tabs and Home and End to the first and last, each choosing its view at once; each tab
 * names the view it controls.
 *
 * Below 760 px (the UXA's `docs/ux/narrow-top-bar.md`): one row still; the tabs scroll sideways in their strip, the
 * chosen one scrolled into view; the "No login" mark stays, cut to its bold words; and the end's controls go into the
 * More popover. They are the same components, moved, not copies: they are rendered once, through a portal, into one
 * element that the bar or the open popover holds. So their state stays one, also while the popover is closed.
 */
export function TopBar({ view, store, setups }: { readonly view: ShellView; readonly store: ShellStore; readonly setups?: Setups | undefined }) {
  const tabs = tabsFor(view.login, view.workspaces);
  const shown = shownTab(view.tab, view.login, view.workspaces);
  const here = workspaceOfTab(shown);
  const items = view.topBarItems.filter(({ item }) => (here === null
    ? item.workspaces === undefined || item.workspaces.includes(EVERY_WORKSPACE)
    : topBarItemAppearsIn(item, here)));
  const narrow = useNarrow();
  const [moreWanted, setMoreOpen] = useState(false);
  const moreOpen = narrow && moreWanted; // a wide window has no More
  const more = useRef<HTMLDivElement>(null);
  const end = useRef<HTMLDivElement>(null);
  const [moreBody, setMoreBody] = useState<HTMLDivElement | null>(null);
  // The end's controls, rendered once into this element, which is moved between the bar and the popover.
  const controls = useMemo(() => {
    const element = document.createElement('div');
    element.className = 'top-bar-controls';
    return element;
  }, []);
  useLayoutEffect(() => {
    const holder = narrow ? moreBody : end.current;
    if (holder === null) controls.remove();
    else if (controls.parentElement !== holder) holder.appendChild(controls);
  });
  useEffect(() => () => { controls.remove(); }, [controls]);
  // Moved in from the body's ref, which comes before the Popover's own layout effect: so it measures and places itself
  // with the controls in it, not empty.
  const holdInMore = useCallback((body: HTMLDivElement | null) => {
    if (body !== null && controls.parentElement !== body) body.appendChild(controls);
    setMoreBody(body);
  }, [controls]);
  const closeMore = () => {
    setMoreOpen(false);
    more.current?.querySelector<HTMLElement>(':scope > button')?.focus();
  };
  // A key inside the moved controls bubbles to the popover in the page, but not through React (the portal's parent is
  // here): so Escape is heard on the element itself.
  useEffect(() => {
    if (!moreOpen) return undefined;
    const onKey = (event: globalThis.KeyboardEvent) => { if (event.key === 'Escape') closeMore(); };
    controls.addEventListener('keydown', onKey);
    return () => { controls.removeEventListener('keydown', onKey); };
  });
  // The focus goes into the popover when it opens (the SDK's Popover leaves it to its user), so that Escape works at once.
  useEffect(() => {
    if (moreOpen && moreBody !== null && !controls.contains(document.activeElement)) {
      controls.querySelector<HTMLElement>('button:not([disabled]), [href], input, select, [tabindex]:not([tabindex="-1"])')?.focus();
    }
  }, [moreOpen, moreBody, controls]);
  // The chosen tab in sight when the strip scrolls (narrow), by a click or the keys.
  useEffect(() => {
    const tab = document.getElementById(tabId(shown));
    if (typeof tab?.scrollIntoView === 'function') tab.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [shown, narrow]);
  const choose = (tab: Tab) => {
    store.setTab(tab);
    const hash = hashOf({ tab, entry: tab === SETTINGS ? view.settingsEntry : null });
    if (window.location.hash !== hash) {
      window.history.replaceState(null, '', hash === '' ? `${window.location.pathname}${window.location.search}` : hash);
    }
  };
  const onKeyDown = (event: KeyboardEvent<HTMLButtonElement>) => {
    const at = tabs.indexOf(shown);
    const next = { ArrowRight: at + 1, ArrowLeft: at - 1, Home: 0, End: tabs.length - 1 }[event.key];
    if (next === undefined) return;
    event.preventDefault();
    const tab = tabs[(next + tabs.length) % tabs.length] ?? shown;
    choose(tab);
    document.getElementById(tabId(tab))?.focus();
  };
  // The "No login" mark never goes into the popover: it must never be missed.
  const noLogin = view.login?.mode === 'none';
  const loginStatus = <LoginStatus login={view.login} ended={view.live === 'logged-out'} setups={setups} />;
  return (
    <header className={narrow ? 'top-bar narrow' : 'top-bar'}>
      <Logo />
      <nav aria-label="Views" className="view-nav">
        <div role="tablist" aria-label="Views" className="view-tabs">
          {tabs.map((tab) => (
            <button
              key={tab}
              id={tabId(tab)}
              type="button"
              role="tab"
              aria-selected={tab === shown}
              aria-controls={workspaceOfTab(tab) === view.workspace ? panelId(VIEW) : tab === shown ? panelId(tab) : undefined}
              tabIndex={tab === shown ? 0 : -1}
              className={tab === shown ? 'view-tab selected' : 'view-tab'}
              onClick={() => { choose(tab); }}
              onKeyDown={onKeyDown}
            >
              {tabLabel(tab, view.workspaces)}
            </button>
          ))}
        </div>
      </nav>
      <div className="top-bar-end" ref={end}>
        {narrow && noLogin && loginStatus}
        {narrow && (
          <div className="top-bar-more-control" ref={more}>
            <IconButton icon={MenuIcon} label="More" expanded={moreOpen} hasPopup="dialog"
              onClick={() => { if (moreOpen) closeMore(); else setMoreOpen(true); }} />
            <Popover open={moreOpen} label="More" onClose={closeMore}>
              <div className="top-bar-more-popover" ref={holdInMore} />
            </Popover>
          </div>
        )}
      </div>
      {createPortal(
        <>
          {items.length > 0 && (
            <div className="top-bar-items">
              {items.map((entry) => <TopBarSlot key={entry.key} entry={entry} store={store} />)}
            </div>
          )}
          <LookControl view={view} store={store} />
          {setups === undefined ? null : <SetupsControl setups={setups} />}
          <Clock mode={view.clock} onChange={(mode) => { store.setClock(mode); }} />
          {hasTemporalPlugin(view) ? <TimeControl view={view} store={store} /> : null}
          {narrow && noLogin ? null : loginStatus}
          <HelpMenu store={store} labelled={narrow} />
        </>,
        controls,
      )}
    </header>
  );
}

/** One plugin's item; one that fails makes its plugin DEGRADED and leaves the top bar alone. */
function TopBarSlot({ entry, store }: { readonly entry: TopBarEntry; readonly store: ShellStore }) {
  const Item = entry.item.component;
  return (
    <div className="top-bar-item">
      <ErrorBoundary
        name={entry.pluginId}
        onError={(error) => {
          store.observe(entry.pluginId, { state: 'DEGRADED', detail: `top bar item ${entry.item.id} failed: ${error.message}` });
        }}
      >
        <Item />
      </ErrorBoundary>
    </div>
  );
}

/**
 * Who works here (ADR-0022). The no-login mode gets a mark that cannot be missed, so that nobody
 * takes it for a protected system. Below 760 px only its bold words show (`.no-login-full` is visually hidden);
 * the whole sentence stays for screen readers and as the tooltip.
 */
function LoginStatus({ login, ended, setups }: {
  readonly login: LoginInfo | null; readonly ended: boolean; readonly setups?: Setups | undefined;
}) {
  // One logout at a time: a second click while the setup's last save runs does nothing (review F4).
  const [loggingOut, setLoggingOut] = useState(false);
  if (login === null) return null;
  if (login.mode === 'none') {
    const who = login.user?.name ?? 'the local user';
    return (
      <p role="status" aria-label="Login" className="no-login" title={`No login: everyone who reaches this server works as ${who}, with all permissions.`}>
        <strong>No login</strong><span className="no-login-full">: everyone who reaches this server works as {who}, with all permissions.</span>
      </p>
    );
  }
  // Once the login has ended, the Status panel offers "Log in again" (CDA's Keycloak check, 2026-10-14).
  const status = ended ? 'Login ended' : login.user === null ? 'Not logged in' : `Logged in as ${login.user.name}`;
  return (
    <div className="login">
      <p role="status" aria-label="Login" title={status}>{status}</p>
      {login.user !== null && !ended && (
        <button
          type="button"
          aria-disabled={loggingOut}
          onClick={() => {
            if (loggingOut) return;
            setLoggingOut(true);
            void logOut(fetch, undefined, () => setups?.finish() ?? Promise.resolve());
          }}
        >
          Log out
        </button>
      )}
    </div>
  );
}
