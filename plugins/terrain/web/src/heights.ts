// `emc2.heights` (SDK 1.14.0, CR-0068 part 5): the heights of the ground for the shell's position field, provided by terrain's web part
// through its endpoint `GET heights` (the brief's function 18). The server needs a login only (ADR-0075 point 4, the owner's ASU A).
import { HEIGHTS_MAX_POSITIONS, type HeightService, type Position } from '@emc2/plugin-sdk';
import { getHeights } from './api.ts';

/** The service: `heightAt` makes one `GET` for all its positions. */
export function createHeightService(serverBase: string): HeightService {
  return {
    heightAt(positions: readonly Position[]): Promise<readonly (number | null)[]> {
      if (positions.length < 1 || positions.length > HEIGHTS_MAX_POSITIONS) {
        return Promise.reject(new Error(`heightAt takes 1 to ${String(HEIGHTS_MAX_POSITIONS)} positions, not ${String(positions.length)}`));
      }
      // a position's third number is ignored: only longitude and latitude go to the server
      const flat = positions.map((p): Position => [p[0], p[1]]);
      for (const [index, [lon, lat]] of flat.entries()) {
        if (!Number.isFinite(lon) || !Number.isFinite(lat) || Math.abs(lon) > 180 || Math.abs(lat) > 90) {
          return Promise.reject(new Error(`position ${String(index + 1)} is not a longitude within -180 to 180 and a latitude within -90 to 90 (the order is longitude, latitude)`));
        }
      }
      return getHeights(serverBase, flat);
    },
  };
}
