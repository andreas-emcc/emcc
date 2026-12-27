/**
 * ADR-0074 point 10 (M12 C4): which of the shell's two layer file dialogs is open. `ctx.ui.openLayerExport(layerId)`
 * and `ctx.ui.openLayerImport()` open them; the shell draws them (`LayerFileDialog.tsx`). One at a time: opening one
 * replaces the other.
 */
import type { Unsubscribe } from '@emc2/plugin-sdk';

/** The open dialog: the export of a layer, or the import into the workspace shown when it was opened (point 7). */
export type LayerFileDialog =
  | { readonly kind: 'export'; readonly layerId: string; readonly opened: number }
  | { readonly kind: 'import'; readonly workspace: string; readonly opened: number }
  | null;

export class LayerFileDialogs {
  private open: LayerFileDialog = null;
  private count = 0;
  private readonly listeners = new Set<() => void>();

  readonly subscribe = (listener: () => void): Unsubscribe => {
    this.listeners.add(listener);
    return () => { this.listeners.delete(listener); };
  };

  readonly current = (): LayerFileDialog => this.open;

  openExport(layerId: string): void {
    this.set({ kind: 'export', layerId, opened: ++this.count });
  }

  openImport(workspace: string): void {
    this.set({ kind: 'import', workspace, opened: ++this.count });
  }

  close(): void {
    this.set(null);
  }

  private set(open: LayerFileDialog): void {
    this.open = open;
    for (const l of [...this.listeners]) l();
  }
}
