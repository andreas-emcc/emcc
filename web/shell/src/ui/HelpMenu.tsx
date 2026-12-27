import { Button, IconButton, Menu, Popover } from '@emc2/plugin-sdk';
import { CircleQuestionMark } from 'lucide-react';
import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { Health } from '../ServerStatus.tsx';
import { ADMIN_MANUAL_PATH, helpItems, LICENCES_PATH, MANUAL_PATH, versionLine } from './help.ts';
import { StatusPanel } from './StatusPanel.tsx';
import type { ShellStore } from './store.ts';

type Answer = { kind: 'loading' } | { kind: 'ok'; health: Health } | { kind: 'failed' };

/**
 * The "?" button at the right end of the top bar (M9 RC2, owner ACQ): a small menu with the user manual (a new tab)
 * and the version of the release that runs, shown only inside the menu (owner). Both come from `GET /api/health`,
 * asked each time the menu opens.
 *
 * M10 C3: "Status" opens what the Status panel showed (the server, the live picture, the setup, the plugins) in a
 * pop-over of its own at the button, closed with Close or Escape; the panel is gone. "Licences" opens the release's
 * third-party notices in a new tab (`/licences`), greyed out as "Licences not installed" without them. M10 (owner AMH A):
 * "Administrators manual", after Manual, opens `/manual/admin/` the same way.
 *
 * `labelled` (in the top bar's More popover, below 760 px): the button shows the word "Help" beside its icon.
 */
export function HelpMenu({ store, doFetch = fetch, labelled = false }: {
  readonly store?: ShellStore; readonly doFetch?: typeof fetch; readonly labelled?: boolean;
}) {
  const [open, setOpen] = useState(false);
  const [statusOpen, setStatusOpen] = useState(false);
  const [answer, setAnswer] = useState<Answer>({ kind: 'loading' });
  const wrapper = useRef<HTMLDivElement>(null);
  const body = useRef<HTMLDivElement>(null);
  const statusBody = useRef<HTMLDivElement>(null);
  const focusButton = () => { wrapper.current?.querySelector<HTMLElement>(':scope > button')?.focus(); };
  const close = () => {
    setOpen(false);
    focusButton();
  };
  const closeStatus = () => {
    setStatusOpen(false);
    focusButton();
  };
  useEffect(() => {
    if (!open) return undefined;
    const controller = new AbortController();
    doFetch('/api/health', { signal: controller.signal })
      .then(async (response) => {
        if (!response.ok) throw new Error(`HTTP ${String(response.status)}`);
        setAnswer({ kind: 'ok', health: (await response.json()) as Health });
      })
      .catch(() => { if (!controller.signal.aborted) setAnswer({ kind: 'failed' }); });
    return () => { controller.abort(); };
  }, [open, doFetch]);
  // The focus moves into the menu, so that Escape works at once; the Menu takes it when it has an enabled item.
  // A layout effect, so that it runs in the commit that drew the menu or the answer. As a passive effect it could still
  // be pending when an item was chosen at once: it then ran after close() had given the focus back to the button, took
  // it into the closing menu, and left it on the page (found as HelpMenu.test.tsx's failure under load, 2026-12-19).
  useLayoutEffect(() => {
    const el = body.current;
    if (open && el !== null && !el.contains(document.activeElement)) el.focus();
  }, [open, answer]);
  useEffect(() => {
    if (statusOpen) statusBody.current?.focus();
  }, [statusOpen]);
  const health = answer.kind === 'ok' ? answer.health : null;
  const toggle = () => {
    if (open) {
      close();
    } else {
      setStatusOpen(false);
      setAnswer({ kind: 'loading' });
      setOpen(true);
    }
  };
  return (
    <div className="help-control" ref={wrapper}>
      {labelled
        ? <Button icon={CircleQuestionMark} expanded={open} hasPopup="menu" onClick={toggle}>Help</Button>
        : <IconButton icon={CircleQuestionMark} label="Help" expanded={open} hasPopup="menu" onClick={toggle} />}
      <Popover open={open} label="Help" onClose={close}>
        <div className="help-popover" ref={body} tabIndex={-1}>
          {open && <Menu
            label="Help"
            items={helpItems(answer.kind === 'loading' ? null : health ?? {}, store !== undefined)}
            onChoose={(id) => {
              if (id === 'status') {
                setOpen(false);
                setStatusOpen(true); // its effect moves the focus into it
                return;
              }
              if (id === 'manual') window.open(MANUAL_PATH, '_blank', 'noopener');
              if (id === 'admin-manual') window.open(ADMIN_MANUAL_PATH, '_blank', 'noopener');
              if (id === 'licences') window.open(LICENCES_PATH, '_blank', 'noopener');
              close();
            }}
          />}
          <p className="help-version">{answer.kind === 'loading' ? 'Loading…' : versionLine(health?.version)}</p>
        </div>
      </Popover>
      {store !== undefined && (
        <Popover open={statusOpen} label="Status" onClose={closeStatus}>
          <div className="help-status" ref={statusBody} tabIndex={-1}>
            {statusOpen && <StatusPanel store={store} />}
            <Button onClick={closeStatus}>Close</Button>
          </div>
        </Popover>
      )}
    </div>
  );
}
