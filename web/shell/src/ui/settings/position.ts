/**
 * M12 C5 (ADR-0075; SDK 1.14.0, CR-0068 parts 4 and 5): what the settings form's position field needs besides the SDK's
 * own helpers (`positionShape`, `positionOf`, `positionValue`): the services it reaches through the shell, and the pure
 * parts of the field, kept apart from the component so that they are tested on their own.
 */
import type { CoordinateService, FetchResult, Geometry, HeightService, MapView, Position, Uuid } from '@emc2/plugin-sdk';

/**
 * What the form's position field reaches through the shell (ADR-0075 points 2 to 4). Each service may be missing: the
 * plugin that provides it is not installed, not loaded yet, or failed; the field then says what it cannot do.
 */
export interface PositionServices {
  /** `emc2.coordinates` (`coordinates`): the user's format, and text in any format it reads. */
  readonly coordinates: () => Promise<CoordinateService | null>;
  /** `emc2.heights` (`terrain`): the terrain's height at a position. */
  readonly heights: () => Promise<HeightService | null>;
  /** `emc2.map-view` (`map-view-2d`): the map of the workspace last shown, its centre and its selection. */
  readonly mapView: () => Promise<MapView | null>;
  /** The objects with these ids, for the selected object's position. */
  readonly objects: (ids: readonly Uuid[]) => Promise<FetchResult>;
  /** Whether a workspace's map has been shown since the start: before that, its centre is only where it started. */
  readonly mapSeen: () => boolean;
  /**
   * "Pick on map" (ADR-0075 point 3, owner ASR A): shows the map of the workspace last shown with a bar naming the
   * field, lets the user click a point, and comes back to Settings as it was. Null when cancelled (Esc, the bar's
   * Cancel, a click on a view tab) or when there is no map.
   */
  readonly pick: (fieldLabel: string) => Promise<Position | null>;
}

/** The decimal degrees shown under the field and offered without the coordinates plugin: 6 decimals, about 0.1 m. */
export const DECIMALS = 6;

/** "15.123456, 62.123456": longitude first (ADR-0007), as the text box takes it without the coordinates plugin. */
export function decimalText(position: Position): string {
  return `${position[0].toFixed(DECIMALS)}, ${position[1].toFixed(DECIMALS)}`;
}

/** The line under the text box: the stored longitude and latitude in decimal degrees. */
export function storedLine(position: Position): string {
  return `Longitude ${position[0].toFixed(DECIMALS)}°, latitude ${position[1].toFixed(DECIMALS)}° (WGS84)`;
}

const NUMBER = /^[+-]?(?:\d+(?:\.\d*)?|\.\d+)$/;

/**
 * Text in decimal degrees, longitude first: two numbers separated by a comma, a semicolon or spaces. For the field
 * without the coordinates plugin (ADR-0075 point 2). The ranges are the field's own check, not this one's.
 */
export function parseDecimal(text: string): { readonly position: Position } | { readonly error: string } {
  const parts = text.trim().split(/\s*[,;]\s*|\s+/).filter((p) => p !== '');
  if (parts.length !== 2 || !parts.every((p) => NUMBER.test(p))) {
    return { error: 'Write the longitude and the latitude in decimal degrees, longitude first, e.g. 17.312, 62.391.' };
  }
  return { position: [Number(parts[0]), Number(parts[1])] };
}

/**
 * The position of an object's geometry (ADR-0075 point 2: "its point, or its geometry's centre"): a point's own; a
 * circle's, an ellipse's and an arc band's centre; else the centre of the box around its positions, across the
 * antimeridian where that box is the narrower one.
 */
export function geometryCentre(geometry: Geometry): Position {
  switch (geometry.type) {
    case 'Point': return [geometry.coordinates[0], geometry.coordinates[1]];
    case 'Circle':
    case 'Ellipse':
    case 'ArcBand': return [geometry.center[0], geometry.center[1]];
    case 'MultiPoint':
    case 'LineString':
    case 'Corridor': return boxCentre(geometry.coordinates);
    case 'Polygon': return boxCentre(geometry.coordinates[0] ?? []);
  }
}

function boxCentre(positions: readonly Position[]): Position {
  if (positions.length === 0) return [0, 0];
  const lats = positions.map((p) => p[1]);
  const lons = positions.map((p) => p[0]);
  const latitude = (Math.min(...lats) + Math.max(...lats)) / 2;
  const west = Math.min(...lons);
  const east = Math.max(...lons);
  // Across the antimeridian the box is the one of the longitudes taken from 0 to 360, when that one is narrower
  const shifted = lons.map((l) => (l < 0 ? l + 360 : l));
  const westShifted = Math.min(...shifted);
  const eastShifted = Math.max(...shifted);
  if (eastShifted - westShifted < east - west) {
    const middle = (westShifted + eastShifted) / 2;
    return [middle > 180 ? middle - 360 : middle, latitude];
  }
  return [(west + east) / 2, latitude];
}

/** What "Selected object" found: one object's position, or why there is none to take. */
export type Selected = { readonly position: Position } | { readonly why: string };

/** The position of the one object selected on the map (ADR-0075 point 2): none or several selected is said. */
export async function selectedPosition(services: PositionServices): Promise<Selected> {
  const map = await services.mapView();
  if (map === null) return { why: 'No map: there is no selection to take.' };
  const ids = map.selection.value;
  if (ids.length === 0) return { why: 'No object is selected on the map.' };
  if (ids.length > 1) return { why: `${String(ids.length)} objects are selected on the map: select one.` };
  const result = await services.objects(ids);
  const object = result.found[0];
  if (object === undefined) return { why: 'The selected object no longer exists.' };
  return { position: geometryCentre(object.geometry) };
}
