import { useLayoutEffect, useRef } from 'react';
import type { ShellStore, ShellView } from './store.ts';

/**
 * Messages for the user from plugins (`ctx.notify`) and from the shell (overview 4.10). The list is at most 40 % of the
 * window high and scrolls beyond (the review's UX-4, shell.css); a new notification, the last, is scrolled into view.
 */
export function Notifications({ view, store }: { readonly view: ShellView; readonly store: ShellStore }) {
  const list = useRef<HTMLUListElement>(null);
  const newest = view.notifications.at(-1)?.id;
  useLayoutEffect(() => {
    const element = list.current;
    if (element !== null) element.scrollTop = element.scrollHeight;
  }, [newest]);
  if (view.notifications.length === 0) return null;
  const names = new Map(view.plugins.map((p) => [p.id, p.name]));
  return (
    <ul ref={list} className="notifications" aria-label="Notifications" aria-live="polite">
      {view.notifications.map((n) => (
        <li key={n.id} className={`notification notification-${n.severity}`}>
          {n.pluginId !== null && <span className="notification-source">{names.get(n.pluginId) ?? n.pluginId}: </span>}
          <span className="notification-message">{n.message}</span>
          <button
            type="button"
            aria-label="Dismiss"
            onClick={() => {
              store.dismiss(n.id);
            }}
          >
            ×
          </button>
        </li>
      ))}
    </ul>
  );
}
