// The web part's calls to its own server part (the brief, section 6): GET vehicles, GET
// vehicles/{id}/mission (missions.ts), and the two POST endpoints that hand a vehicle over and take it back. Only the emc2 server is reachable from the
// browser (ADR-0030), so every path is under `ctx.serverBase`, and no path or body names a host.

/** One vehicle as `GET vehicles` gives it. */
export interface VehicleRow {
  readonly id: string;
  readonly object: string;
  readonly name: string;
  readonly systemId: number;
  readonly kind: string;
  readonly handedOver: boolean;
  readonly armed: boolean;
  readonly mode: string;
  readonly onGround: boolean;
  /** Metres above home. */
  readonly altitude: number;
  /** Metres a second. */
  readonly speed: number;
  /** Its mission: the number of items, the current one's sequence number (null without a mission), and a version that changes with each upload and clear. */
  readonly mission: { readonly count: number; readonly current: number | null; readonly version: number };
}

/** One link with its vehicles. */
export interface LinkRow {
  readonly id: string;
  readonly name: string;
  readonly state: string;
  readonly degraded: boolean;
  readonly heard: boolean;
  readonly signed: boolean;
  readonly vehicles: readonly VehicleRow[];
}

/** What a call gives: the answer's JSON, or why there is none. */
export type Answer = { readonly ok: true; readonly body: unknown } | { readonly ok: false; readonly status: number; readonly message: string };

/** Every call has a timeout. ECore answers 504 after the endpoint's 5 s, so this only ends a call that never settles. */
export const CALL_TIMEOUT_MS = 10_000;

export class VehiclesServer {
  /** `base` is `ctx.serverBase`, `/api/plugins/mavlink/`. */
  constructor(private readonly base: string) {}

  get(path: string): Promise<Answer> {
    return this.call(path, { method: 'GET', cache: 'no-store' });
  }

  post(path: string): Promise<Answer> {
    return this.call(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}', cache: 'no-store' });
  }

  private async call(path: string, init: RequestInit): Promise<Answer> {
    let response: Response;
    try {
      response = await fetch(`${this.base}${path}`, { ...init, signal: AbortSignal.timeout(CALL_TIMEOUT_MS) });
    } catch (e) {
      const timedOut = e instanceof DOMException && e.name === 'TimeoutError';
      return { ok: false, status: 0, message: timedOut ? 'No answer in time; it may have been done' : 'The server cannot be reached' };
    }
    const body: unknown = await response.json().catch((): unknown => null);
    if (response.ok) return { ok: true, body };
    return { ok: false, status: response.status, message: message(response.status, text(body, 'error')) };
  }
}

/** The links of a `GET vehicles` answer; anything it cannot read is left out. */
export function linksOf(body: unknown): LinkRow[] {
  const links = field(body, 'links');
  if (!Array.isArray(links)) return [];
  return links.flatMap((l: unknown) => {
    const id = text(l, 'id');
    const name = text(l, 'name');
    if (id === null || name === null) return [];
    const vehicles = field(l, 'vehicles');
    return [
      {
        id,
        name,
        state: text(l, 'state') ?? '',
        degraded: field(l, 'degraded') === true,
        heard: field(l, 'heard') === true,
        signed: field(l, 'signed') === true,
        vehicles: Array.isArray(vehicles) ? vehicles.flatMap(vehicleOf) : [],
      },
    ];
  });
}

function vehicleOf(v: unknown): VehicleRow[] {
  const id = text(v, 'id');
  const object = text(v, 'object');
  const name = text(v, 'name');
  if (id === null || object === null || name === null) return [];
  const mission = field(v, 'mission');
  const count = field(mission, 'count');
  const current = field(mission, 'current');
  return [
    {
      id,
      object,
      name,
      systemId: num(field(v, 'systemId')),
      kind: text(v, 'kind') ?? '',
      handedOver: field(v, 'handedOver') === true,
      armed: field(v, 'armed') === true,
      mode: text(v, 'mode') ?? '',
      onGround: field(v, 'onGround') === true,
      altitude: num(field(v, 'altitude')),
      speed: num(field(v, 'speed')),
      mission: { count: num(count), current: typeof current === 'number' ? current : null, version: num(field(mission, 'version')) },
    },
  ];
}

function field(o: unknown, key: string): unknown {
  return typeof o === 'object' && o !== null ? (o as Readonly<Record<string, unknown>>)[key] : undefined;
}

function num(v: unknown): number {
  return typeof v === 'number' && Number.isFinite(v) ? v : 0;
}

function text(o: unknown, key: string): string | null {
  const value = field(o, key);
  return typeof value === 'string' && value !== '' ? value : null;
}

/** The message for a failed call, by the design pattern's list. */
function message(status: number, error: string | null): string {
  switch (status) {
    case 401:
      return 'You are logged out; log in again';
    case 403:
      return 'You may not do this';
    case 504:
      return 'No answer in time; it may have been done';
    default:
      return error ?? `The server answered ${String(status)}`;
  }
}
