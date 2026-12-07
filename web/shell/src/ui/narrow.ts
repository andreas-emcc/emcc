import { useEffect, useMemo, useState } from 'react';

/**
 * The width at and below which the shell is narrow (the UXA's `docs/ux/narrow-top-bar.md` and `narrow-view.md`;
 * Settings' breakpoint): the top bar's end goes into More, and View's side panes lie over the map.
 */
export const NARROW_QUERY = '(max-width: 760px)';

/** Whether the window is narrow; false where the browser has no `matchMedia` (jsdom in tests). */
export function useNarrow(): boolean {
  const query = useMemo(() => (typeof globalThis.matchMedia === 'function' ? globalThis.matchMedia(NARROW_QUERY) : null), []);
  const [narrow, setNarrow] = useState(query?.matches ?? false);
  useEffect(() => {
    if (query === null) return undefined;
    const changed = () => { setNarrow(query.matches); };
    query.addEventListener('change', changed);
    changed();
    return () => { query.removeEventListener('change', changed); };
  }, [query]);
  return narrow;
}
