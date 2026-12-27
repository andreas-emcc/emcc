/**
 * M12 C5 (ADR-0075 point 3, owner ASR A): "Pick on map" for a settings form's position field. The Settings view stays
 * mounted, hidden from sight and focus, while the map of the workspace last shown takes one click; the bar over the
 * map names the field. Escape, the bar's Cancel, the map view's own Escape or right click, and a click on any view tab
 * (A3) end it with nothing taken; then Settings shows again as it was, an open list item and its unsaved edits
 * included.
 */
import type { MapView, Position } from '@emc2/plugin-sdk';
import type { ShellStore } from '../store.ts';

export class MapPick {
  constructor(private readonly store: ShellStore, private readonly mapView: () => Promise<MapView | null>) {}

  /** Lets the user click a point on the map for the field `label`; null when cancelled or without a map. */
  async pick(label: string): Promise<Position | null> {
    const map = await this.mapView();
    if (map === null) return null;
    const controller = new AbortController();
    this.store.setPicking(label);
    // A tab clicked, or the bar's Cancel, ends the pick through the store
    const unsubscribe = this.store.subscribe(() => { if (this.store.getView().picking === null) controller.abort(); });
    try {
      return await map.pickPoint({ signal: controller.signal });
    } catch {
      return null;
    } finally {
      unsubscribe();
      this.store.setPicking(null);
    }
  }
}
