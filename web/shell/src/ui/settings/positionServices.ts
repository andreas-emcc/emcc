/**
 * M12 C5 (ADR-0075 points 2 to 4): the settings form's position services, as the shell's boot gives them: the plugins'
 * `emc2.coordinates`, `emc2.heights` and `emc2.map-view` once they are loaded, the objects of the live connection, and
 * "Pick on map" through the store (`MapPick`).
 */
import { COORDINATES, HEIGHTS, MAP_VIEW, type FetchResult, type ServiceKey, type Uuid } from '@emc2/plugin-sdk';
import type { ShellStore } from '../store.ts';
import { MapPick } from './mapPick.ts';
import type { PositionServices } from './position.ts';

export function positionServices(
  store: ShellStore,
  connection: { getObjects(ids: readonly Uuid[]): Promise<FetchResult> },
  service: <T>(key: ServiceKey<T>) => Promise<T | null>,
): PositionServices {
  const mapView = () => service(MAP_VIEW);
  const pick = new MapPick(store, mapView);
  return {
    coordinates: () => service(COORDINATES),
    heights: () => service(HEIGHTS),
    mapView,
    objects: (ids) => connection.getObjects(ids),
    mapSeen: () => store.getView().mapSeen,
    pick: (label) => pick.pick(label),
  };
}
