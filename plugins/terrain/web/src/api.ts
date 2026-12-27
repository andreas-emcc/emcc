// The calls to this plugin's own server part (ADR-0030: the browser talks only to the emc2 server).
// Every answer is checked before it is used; an error answer carries the server's reason.
import type { Position } from '@emc2/plugin-sdk';

/** Range and bearing between two points, from the server's geodesy (ADR-0049 point 2). */
export interface RangeResult {
  /** Metres. */
  readonly distance: number;
  /** Degrees from true north at the first point. */
  readonly initialBearing: number;
  /** Degrees from true north at the second point. */
  readonly finalBearing: number;
  /** The final bearing plus 180 degrees, normalised. */
  readonly backBearing: number;
  /** Half way along the geodesic, where the label goes. */
  readonly midpoint: Position;
}

/** A viewshed: the visible ground as areas with holes (ADR-0049 point 8). */
export interface ViewshedResult {
  /** Each area is its rings, the exterior first, each ring closed, in longitude, latitude. */
  readonly areas: readonly (readonly (readonly Position[])[])[];
  /** The DTED level the raster was planned at; `null` when it was planned at a GeoTIFF file (M10, function 13). */
  readonly level: number | null;
  /** The data the raster was planned at, in words: `DTED level 2`, `GeoTIFF 2 m`. */
  readonly source: string;
  /** The ground spacing of the raster, metres; 0 when the server does not say. */
  readonly spacing: number;
  /** The files and DTED cells read. */
  readonly cells: number;
  readonly heightCells: number;
  /** How many times the tolerance was doubled to fit the map's limits. */
  readonly simplified: number;
  readonly leftOut: number;
  readonly partlyWithoutData: boolean;
  /** Some ground within the range took its height from a source coarser than the raster's spacing (function 13). */
  readonly partlyFromCoarser: boolean;
  /** The WMS tiles read (M12, function 14); 0 from an older server. */
  readonly wmsTiles: number;
  /** The WMS was on and some ground lacked its tiles in time: it took the next source's heights (function 16). */
  readonly partlyWithoutWmsHeights: boolean;
  readonly millis: number;
  readonly notes: readonly string[];
}

/** What `GET /status` says about the height data. */
export interface HeightStatus {
  readonly state: 'building' | 'ready' | 'notSet' | 'notReadable' | 'noFolders';
  /** The DTED cells in the index. */
  readonly cells: number;
  /** The GeoTIFF files in the index (M10, function 13). */
  readonly geoTiffFiles: number;
  /** The WMS is on (M12, function 14): it may serve heights where the folder holds none. */
  readonly wmsEnabled: boolean;
  /** The WMS tiles kept (M12). */
  readonly wmsTiles: number;
  /** ECore's words for why the folder cannot be read (for example "outside the emcc folder"); empty when there is none. */
  readonly reason: string;
}

/** Why a call failed, in words for the user. */
export class TerrainError extends Error {
  readonly status: number;

  constructor(message: string, status: number) {
    super(message);
    this.name = 'TerrainError';
    this.status = status;
  }
}

export interface ViewshedRequest {
  readonly observer: Position;
  readonly observerHeight: number;
  readonly targetHeight: number;
  readonly maxRange: number;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function num(value: unknown, what: string): number {
  if (typeof value !== 'number' || !Number.isFinite(value)) throw new TerrainError(`The server's answer has no number "${what}".`, 502);
  return value;
}

function position(value: unknown, what: string): Position {
  if (!Array.isArray(value) || value.length < 2) throw new TerrainError(`The server's answer has no position "${what}".`, 502);
  return [num(value[0], what), num(value[1], what)];
}

/** The reason an error answer carries, or a sentence for the status. */
async function failure(response: Response): Promise<TerrainError> {
  let reason = '';
  try {
    const body: unknown = await response.json();
    if (isRecord(body) && typeof body['error'] === 'string') reason = body['error'];
  } catch {
    // an answer without a JSON body: the status says enough
  }
  const text = reason === '' ? '' : reason.charAt(0).toUpperCase() + reason.slice(1) + (/[.!?]$/.test(reason) ? '' : '.');
  switch (response.status) {
    case 401:
      return new TerrainError('You are logged out. Log in again.', 401);
    case 403:
      return new TerrainError('You may not use the terrain tools.', 403);
    case 413:
      return new TerrainError(text === '' ? 'The request is too large.' : text, 413);
    case 504:
      return new TerrainError('The server did not answer in time. The request may have run: try again in a moment.', 504);
    case 503:
      return new TerrainError(text === '' ? 'The server could not answer now. Try again.' : `${text} Try again later.`, 503);
    default:
      return new TerrainError(text === '' ? `The server answered ${String(response.status)}.` : text, response.status);
  }
}

async function post(serverBase: string, path: string, body: unknown, signal: AbortSignal | undefined): Promise<unknown> {
  let response: Response;
  try {
    response = await fetch(`${serverBase}${path}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      ...(signal === undefined ? {} : { signal }),
    });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') throw error;
    throw new TerrainError('The server cannot be reached.', 0);
  }
  if (!response.ok) throw await failure(response);
  return response.json();
}

/** Range and bearing from `from` to `to`; the server computes it (the web SDK has no geodesy). */
export async function postRange(serverBase: string, from: Position, to: Position, signal?: AbortSignal): Promise<RangeResult> {
  const body = await post(serverBase, 'range', { from: [from[0], from[1]], to: [to[0], to[1]] }, signal);
  if (!isRecord(body)) throw new TerrainError("The server's answer is not an object.", 502);
  return {
    distance: num(body['distance'], 'distance'),
    initialBearing: num(body['initialBearing'], 'initialBearing'),
    finalBearing: num(body['finalBearing'], 'finalBearing'),
    backBearing: num(body['backBearing'], 'backBearing'),
    midpoint: position(body['midpoint'], 'midpoint'),
  };
}

/** The viewshed from an observer's point. */
export async function postViewshed(serverBase: string, request: ViewshedRequest, signal?: AbortSignal): Promise<ViewshedResult> {
  const body = await post(
    serverBase,
    'viewshed',
    {
      observer: [request.observer[0], request.observer[1]],
      observerHeight: request.observerHeight,
      targetHeight: request.targetHeight,
      maxRange: request.maxRange,
    },
    signal,
  );
  if (!isRecord(body) || !Array.isArray(body['areas'])) throw new TerrainError("The server's answer has no areas.", 502);
  const areas = body['areas'].map((area: unknown) => {
    if (!Array.isArray(area)) throw new TerrainError("The server's answer has a bad area.", 502);
    return area.map((ring: unknown) => {
      if (!Array.isArray(ring)) throw new TerrainError("The server's answer has a bad ring.", 502);
      return ring.map((p: unknown) => position(p, 'ring position'));
    });
  });
  const notes = Array.isArray(body['notes']) ? body['notes'].filter((n: unknown): n is string => typeof n === 'string') : [];
  return {
    areas,
    ...sourceOf(body),
    cells: num(body['cells'], 'cells'),
    heightCells: num(body['heightCells'], 'heightCells'),
    simplified: num(body['simplified'], 'simplified'),
    leftOut: num(body['leftOut'], 'leftOut'),
    partlyWithoutData: body['partlyWithoutData'] === true,
    partlyFromCoarser: body['partlyFromCoarser'] === true,
    ...wmsOf(body),
    millis: num(body['millis'], 'millis'),
    notes,
  };
}

/** What an answer says about the WMS (M12): its tiles read and whether some ground went without them; an older server says neither. */
function wmsOf(body: Record<string, unknown>): { readonly wmsTiles: number; readonly partlyWithoutWmsHeights: boolean } {
  const tiles = body['wmsTiles'];
  return { wmsTiles: typeof tiles === 'number' && Number.isFinite(tiles) ? tiles : 0, partlyWithoutWmsHeights: body['partlyWithoutWmsHeights'] === true };
}

/** The data an answer was planned at: the DTED level (`null` for a GeoTIFF file), its words and the raster's spacing; an older server says only the level. */
function sourceOf(body: Record<string, unknown>): { readonly level: number | null; readonly source: string; readonly spacing: number } {
  const level = typeof body['level'] === 'number' && Number.isFinite(body['level']) ? body['level'] : null;
  const source = typeof body['source'] === 'string' && body['source'] !== '' ? body['source'] : level === null ? 'GeoTIFF' : `DTED level ${String(level)}`;
  const spacing = typeof body['spacing'] === 'number' && Number.isFinite(body['spacing']) ? body['spacing'] : 0;
  return { level, source, spacing };
}

/** What the server's index of height data says. */
export async function getHeightStatus(serverBase: string, signal?: AbortSignal): Promise<HeightStatus> {
  let response: Response;
  try {
    response = await fetch(`${serverBase}status`, signal === undefined ? {} : { signal });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') throw error;
    throw new TerrainError('The server cannot be reached.', 0);
  }
  if (!response.ok) throw await failure(response);
  const body: unknown = await response.json();
  if (!isRecord(body)) throw new TerrainError("The server's answer is not an object.", 502);
  const state = body['state'];
  if (state !== 'building' && state !== 'ready' && state !== 'notSet' && state !== 'notReadable' && state !== 'noFolders') {
    throw new TerrainError("The server's answer has an unknown state.", 502);
  }
  const reason = body['reason'];
  const files = body['geoTiffFiles'];
  const wms = isRecord(body['wms']) ? body['wms'] : {};
  const kept = wms['tiles'];
  return {
    state,
    cells: num(body['cells'], 'cells'),
    geoTiffFiles: typeof files === 'number' && Number.isFinite(files) ? files : 0,
    wmsEnabled: wms['enabled'] === true,
    wmsTiles: typeof kept === 'number' && Number.isFinite(kept) ? kept : 0,
    reason: typeof reason === 'string' ? reason : '',
  };
}

/** One band of a height map: the ground from `lowest` up to `highest` metres, as areas with holes. */
export interface HeightMapBand {
  /** 0 is the lowest band. */
  readonly index: number;
  readonly lowest: number;
  readonly highest: number;
  /** Each area is its rings, the exterior first, each ring closed, in longitude, latitude. */
  readonly areas: readonly (readonly (readonly Position[])[])[];
}

/** A height map in a circle (the brief's function 10): 16 equal bands of height, or one band for flat ground. */
export interface HeightMapResult {
  /** From the lowest band to the highest. */
  readonly bands: readonly HeightMapBand[];
  /** The highest ground inside the circle: where, and how high in metres above mean sea level. */
  readonly highestPosition: Position;
  readonly highestHeight: number;
  /** The lowest ground inside the circle, metres above mean sea level. */
  readonly lowest: number;
  /** As a viewshed's: the DTED level, or `null` for a GeoTIFF file. */
  readonly level: number | null;
  readonly source: string;
  readonly spacing: number;
  readonly cells: number;
  readonly heightCells: number;
  readonly simplified: number;
  readonly leftOut: number;
  readonly partlyWithoutData: boolean;
  readonly partlyFromCoarser: boolean;
  readonly wmsTiles: number;
  readonly partlyWithoutWmsHeights: boolean;
  readonly millis: number;
  readonly notes: readonly string[];
}

export interface HeightMapRequest {
  readonly center: Position;
  /** Metres. */
  readonly radius: number;
}

function areasOf(value: unknown): (readonly Position[])[][] {
  if (!Array.isArray(value)) throw new TerrainError("The server's answer has no areas.", 502);
  return value.map((area: unknown) => {
    if (!Array.isArray(area)) throw new TerrainError("The server's answer has a bad area.", 502);
    return area.map((ring: unknown) => {
      if (!Array.isArray(ring)) throw new TerrainError("The server's answer has a bad ring.", 502);
      return ring.map((p: unknown) => position(p, 'ring position'));
    });
  });
}

/** The height map of a circle; the server reads the heights and draws the bands' areas. */
export async function postHeightMap(serverBase: string, request: HeightMapRequest, signal?: AbortSignal): Promise<HeightMapResult> {
  const body = await post(serverBase, 'heightmap', { center: [request.center[0], request.center[1]], radius: request.radius }, signal);
  if (!isRecord(body) || !Array.isArray(body['bands']) || body['bands'].length === 0) throw new TerrainError("The server's answer has no bands.", 502);
  const bands = body['bands'].map((band: unknown, at: number): HeightMapBand => {
    if (!isRecord(band)) throw new TerrainError("The server's answer has a bad band.", 502);
    return { index: at, lowest: num(band['lowest'], 'band lowest'), highest: num(band['highest'], 'band highest'), areas: areasOf(band['areas']) };
  });
  const highest = body['highest'];
  if (!isRecord(highest)) throw new TerrainError("The server's answer has no highest point.", 502);
  const notes = Array.isArray(body['notes']) ? body['notes'].filter((n: unknown): n is string => typeof n === 'string') : [];
  return {
    bands,
    highestPosition: position(highest['position'], 'highest position'),
    highestHeight: num(highest['height'], 'highest height'),
    lowest: num(body['lowest'], 'lowest'),
    ...sourceOf(body),
    cells: num(body['cells'], 'cells'),
    heightCells: num(body['heightCells'], 'heightCells'),
    simplified: num(body['simplified'], 'simplified'),
    leftOut: num(body['leftOut'], 'leftOut'),
    partlyWithoutData: body['partlyWithoutData'] === true,
    partlyFromCoarser: body['partlyFromCoarser'] === true,
    ...wmsOf(body),
    millis: num(body['millis'], 'millis'),
    notes,
  };
}

/** A position's degrees for the `at` query: plain decimals the server reads, never an exponent (`1e-7`), to 9 decimals (about 0.1 mm) at most. */
function degrees(value: number): string {
  const text = value.toFixed(9).replace(/\.?0+$/, '');
  return text === '-0' || text === '' ? '0' : text;
}

/**
 * The heights at some positions (M12, the brief's function 18): `GET heights?at=<lon>,<lat>;…`, one entry per position in order, metres or
 * `null` where no source has data. The server needs a login only. Any answer but 200 is a `TerrainError` with the status and the server's reason.
 */
export async function getHeights(serverBase: string, positions: readonly Position[], signal?: AbortSignal): Promise<readonly (number | null)[]> {
  const at = positions.map(([lon, lat]) => `${degrees(lon)},${degrees(lat)}`).join(';');
  let response: Response;
  try {
    response = await fetch(`${serverBase}heights?at=${encodeURIComponent(at)}`, signal === undefined ? {} : { signal });
  } catch (error) {
    if (error instanceof DOMException && error.name === 'AbortError') throw error;
    throw new TerrainError('The server cannot be reached.', 0);
  }
  if (response.status !== 200) {
    let reason = '';
    try {
      const body: unknown = await response.json();
      if (isRecord(body) && typeof body['error'] === 'string') reason = body['error'];
    } catch {
      // an answer without a JSON body: the status says enough
    }
    throw new TerrainError(`The terrain's heights failed with status ${String(response.status)}${reason === '' ? '' : `: ${reason}`}`, response.status);
  }
  const body: unknown = await response.json();
  const heights = isRecord(body) ? body['heights'] : undefined;
  if (!Array.isArray(heights) || heights.length !== positions.length) throw new TerrainError("The server's answer has not one height for each position.", 502);
  return heights.map((h: unknown) => {
    if (h === null) return null;
    return num(h, 'height');
  });
}
