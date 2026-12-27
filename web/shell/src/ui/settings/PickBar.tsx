/** M12 C5 (ADR-0075 point 3): the bar over the map while a settings field's position is picked (`mapPick.ts`). */
import { Button, Notice } from '@emc2/plugin-sdk';
import { useEffect } from 'react';
import type { ShellStore } from '../store.ts';

/** The bar over the map while a position is picked: what to click, and how to cancel. */
export function PickBar({ label, store }: { readonly label: string; readonly store: ShellStore }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') store.setPicking(null); };
    window.addEventListener('keydown', onKey);
    return () => { window.removeEventListener('keydown', onKey); };
  }, [store]);
  return (
    <div className="pick-bar">
      <Notice>
        {/* the Notice is a status (SDK 1.14.0, CR-0068 part 6): a screen reader says what to do when the map comes up */}
        {`Click the position for ${label}. Esc cancels.`}
        {' '}
        <Button onClick={() => { store.setPicking(null); }}>Cancel</Button>
      </Notice>
    </div>
  );
}
