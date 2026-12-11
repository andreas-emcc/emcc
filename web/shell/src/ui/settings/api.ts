/**
 * The settings calls of the server (server/app SettingsController). Every call needs
 * `settings.admin`; the server checks it, hiding the tabs is not the protection. An answer is the
 * value, or a message for the user with the server's problems per JSON Pointer.
 */
import type { DataType, DataTypeDefaults, DisplayChoices } from '@emc2/plugin-sdk';
import { premadeOf, type Premade } from './labeling/model.ts';
import type { Json, JsonObject } from './schema.ts';
import { certificatesOf, importAnswerOf, type ImportAnswer, type ImportRequest, type InstalledCertificates } from './certificates.ts';

export interface Problem {
  /** A JSON Pointer into the values sent; empty for the whole. */
  readonly path: string;
  readonly problem: string;
}

export type Answer<T> =
  | { readonly ok: true; readonly value: T }
  | {
    readonly ok: false; readonly message: string; readonly problems: readonly Problem[];
    /** The server checked the values and refused them (HTTP 400): `problems` say why. */
    readonly invalid?: boolean;
  };

/** `GET /api/settings/plugins/{id}`: the schema is null for a plugin without settings. */
export interface PluginSettingsView {
  readonly schema: Json;
  readonly values: JsonObject;
}

/** SDK 1.9.0 (ADR-0064): a plugin's compute threads, what it declares and why, and what the admin allows it now. */
export interface ComputeThreads {
  readonly declared: number;
  readonly reason: string;
  readonly allowed: number;
}

/** A plugin's server part: enabled or not, its effective state (OK, DEGRADED, FAILED, …) and the detail. */
export interface ServerStatus {
  readonly active: boolean;
  readonly state: string;
  readonly detail: string;
}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

const TIMEOUT_MS = 10_000;

export class SettingsApi {
  private readonly doFetch: typeof fetch;

  constructor(doFetch?: typeof fetch, private readonly timeoutMs = TIMEOUT_MS) {
    // Not stored as `fetch` itself: called as a method of this object, the browser's fetch throws.
    this.doFetch = doFetch ?? ((input, init) => fetch(input, init));
  }

  plugin(pluginId: string): Promise<Answer<PluginSettingsView>> {
    return this.call('GET', pluginPath(pluginId), undefined, 'plugin');
  }

  /** Replaces the plugin's settings with `values`; the answer is the stored values. */
  async savePlugin(pluginId: string, values: JsonObject): Promise<Answer<JsonObject>> {
    const answer = await this.call<{ values: JsonObject }>('PUT', pluginPath(pluginId), values, 'plugin');
    return answer.ok ? { ok: true, value: answer.value.values } : answer;
  }

  /**
   * M10 (owner AJO A): the plugin's server part as `GET /api/plugins` lists it now, for the status
   * line on its Settings entry. Any user may read the list; the Monitor's `/api/monitor` is the admin's.
   */
  async serverStatus(pluginId: string): Promise<Answer<ServerStatus>> {
    const answer = await this.call<unknown>('GET', '/api/plugins', undefined, 'plugin');
    if (!answer.ok) return answer;
    const entry: unknown = Array.isArray(answer.value) ? answer.value.find((e: unknown) => isObject(e) && e['id'] === pluginId) : undefined;
    const status = isObject(entry) ? entry['status'] : undefined;
    return isObject(entry) && typeof entry['active'] === 'boolean' && isObject(status)
      && typeof status['state'] === 'string' && typeof status['detail'] === 'string'
      ? { ok: true, value: { active: entry['active'], state: status['state'], detail: status['detail'] } }
      : refused('The server\'s list of plugins has no status for this plugin.');
  }

  /** ADR-0062 point 3 (M9 C3): the names of the server's TLS credentials, sorted (`settings.admin`). */
  async tlsCredentials(): Promise<Answer<readonly string[]>> {
    const answer = await this.call<{ names?: unknown }>('GET', '/api/settings/tls-credentials', undefined, 'setting');
    if (!answer.ok) return answer;
    const names = answer.value.names;
    return Array.isArray(names) && names.every((n) => typeof n === 'string')
      ? { ok: true, value: names }
      : { ok: false, message: 'The server\'s answer has no names.', problems: [] };
  }

  /** SDK 1.9.0: a plugin's compute threads (`settings.admin`). */
  compute(pluginId: string): Promise<Answer<ComputeThreads>> {
    return this.call('GET', `${pluginPath(pluginId)}/compute`, undefined, 'setting');
  }

  /** SDK 1.9.0: the plugin's compute threads, applied at once; the answer is them as stored. */
  saveCompute(pluginId: string, allowed: number): Promise<Answer<ComputeThreads>> {
    return this.call('PUT', `${pluginPath(pluginId)}/compute`, { allowed }, 'setting');
  }

  /** Replaces a data type's behaviour; the answer is the data type as it is now. */
  saveDataType(dataType: string, behaviour: DataTypeDefaults): Promise<Answer<DataType>> {
    return this.call('PUT', dataTypePath(dataType), behaviour as Json, 'data type');
  }

  /** Sets the installation's default look (Settings › General, ADR-0034); the answer is the general settings. */
  saveDefaultLook(look: string): Promise<Answer<{ readonly defaultLook: string }>> {
    return this.call('PUT', '/api/settings/general', { defaultLook: look }, 'setting');
  }

  /** Sets the users' display defaults (Settings › Display; SDK 1.4.0 part 5, ADR-0046 point 3); the answer is them as stored. */
  async saveDisplayDefaults(defaults: DisplayChoices): Promise<Answer<DisplayChoices>> {
    const answer = await this.call<{ defaults: DisplayChoices }>('PUT', '/api/settings/display', defaults as Json, 'setting');
    return answer.ok ? { ok: true, value: answer.value.defaults } : answer;
  }

  /** The premade security labels (Settings › Labeling, T-170). */
  async labeling(): Promise<Answer<Premade>> {
    const answer = await this.call<unknown>('GET', LABELING_PATH, undefined, 'setting');
    return answer.ok ? { ok: true, value: premadeOf(answer.value) } : answer;
  }

  /** Replaces all premade security labels (one Save for the entry, owner OJ B); the answer is them as stored. */
  async saveLabeling(premade: Premade): Promise<Answer<Premade>> {
    const answer = await this.call<unknown>('PUT', LABELING_PATH, premade as unknown as Json, 'setting');
    return answer.ok ? { ok: true, value: premadeOf(answer.value) } : answer;
  }

  /** Sets a data type's behaviour back to its manifest's defaults. */
  resetDataType(dataType: string): Promise<Answer<DataType>> {
    return this.call('DELETE', dataTypePath(dataType), undefined, 'data type');
  }

  /**
   * ADR-0065 (M10 C2): the settings file, as the server wrote it (its text kept as sent, so that numbers keep their exact
   * value), with the name the server gives the download.
   */
  async exportSettings(): Promise<Answer<SettingsFile>> {
    let name = 'emcc-settings.json';
    const answer = await this.request<string>('GET', EXPORT_PATH, undefined, 'setting', async (response) => {
      name = fileNameOf(response.headers.get('Content-Disposition')) ?? name;
      return response.text();
    });
    return answer.ok ? { ok: true, value: { name, text: answer.value } } : answer;
  }

  /** ADR-0065: imports a settings file's text; the answer is the server's report, or why it refused the file whole. */
  async importSettings(text: string): Promise<Answer<ImportReport>> {
    const answer = await this.request<unknown>('POST', IMPORT_PATH, text, 'setting', (response) => response.json());
    if (!answer.ok) return answer.invalid === true ? { ...answer, message: 'The server refused the file; nothing was changed.' } : answer;
    const report = reportOf(answer.value);
    return report === null ? refused('The server sent an answer this page cannot read.') : { ok: true, value: report };
  }

  /** Owner AQI (M11): every installed certificate, read now (`settings.admin`); never a path or a password. */
  async certificates(): Promise<Answer<InstalledCertificates>> {
    const answer = await this.call<unknown>('GET', '/api/settings/certificates', undefined, 'setting');
    if (!answer.ok) return answer;
    const value = certificatesOf(answer.value);
    return value === null ? refused('The server sent an answer this page cannot read.') : { ok: true, value };
  }

  /** C11 (CR-0064): opens the stores on the server and checks them; writes nothing. */
  checkCertificate(request: ImportRequest): Promise<Answer<ImportAnswer>> {
    return this.certificateCall('/api/settings/certificates/check', request);
  }

  /** C11 (CR-0064): checks again, then writes the files and applies them. */
  importCertificate(request: ImportRequest): Promise<Answer<ImportAnswer>> {
    return this.certificateCall('/api/settings/certificates/import', request);
  }

  /** The server's reason is the message: a refusal names its check (and never a password). */
  private async certificateCall(path: string, request: ImportRequest): Promise<Answer<ImportAnswer>> {
    let response: Response;
    try {
      response = await this.doFetch(path, {
        method: 'POST',
        headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
        body: JSON.stringify(request),
        signal: AbortSignal.timeout(Math.max(this.timeoutMs, 60_000)),
      });
    } catch {
      return refused('The server did not answer; nothing is known to have changed. Read the list again.');
    }
    if (response.ok) {
      let value: ImportAnswer | null = null;
      try {
        value = importAnswerOf(await response.json());
      } catch {
        // below
      }
      return value === null ? refused('The server sent an answer this page cannot read.') : { ok: true, value };
    }
    if (response.status === 401) return refused('Your login has ended. Reload the page to log in again.');
    const problems = await problemsOf(response);
    if (problems.length > 0) return refused(`Not imported: ${problems.map((p) => p.problem).join('; ')}.`, problems);
    if (response.status === 403) return refused('This needs the settings.admin permission.');
    if (response.status === 413) return refused('The files are too large: at most 1 MiB each.');
    return refused(`The server answered HTTP ${String(response.status)}; nothing was imported.`);
  }

  private call<T>(method: string, path: string, body: Json | undefined, what: string): Promise<Answer<T>> {
    return this.request<T>(method, path, body === undefined ? undefined : JSON.stringify(body), what,
      async (response) => (await response.json()) as T);
  }

  private async request<T>(method: string, path: string, body: string | undefined, what: string,
    read: (response: Response) => Promise<T>): Promise<Answer<T>> {
    let response: Response;
    try {
      response = await this.doFetch(path, {
        method,
        headers: body === undefined ? { Accept: 'application/json' } : { Accept: 'application/json', 'Content-Type': 'application/json' },
        ...(body === undefined ? {} : { body }),
        signal: AbortSignal.timeout(this.timeoutMs),
      });
    } catch {
      return refused('The server did not answer. Your edits are kept; try again.');
    }
    if (response.ok) {
      try {
        return { ok: true, value: await read(response) };
      } catch {
        return refused('The server sent an answer this page cannot read.');
      }
    }
    switch (response.status) {
      case 400:
        return { ok: false, message: 'The server refused the values; nothing was changed.', problems: await problemsOf(response), invalid: true };
      case 401:
        return refused('Your login has ended. Reload the page to log in again.');
      case 403:
        return refused('This needs the settings.admin permission.');
      case 413:
        return refused('The file is too large for a settings file; nothing was changed.');
      case 404:
        return refused(`The server does not know this ${what}.`);
      default:
        return refused(`The server answered HTTP ${String(response.status)}; nothing was changed.`);
    }
  }
}

const LABELING_PATH = '/api/settings/labeling';
const EXPORT_PATH = '/api/settings/export';
const IMPORT_PATH = '/api/settings/import';

/** ADR-0065: a settings file to save, with the name the server gives it. */
export interface SettingsFile {
  readonly name: string;
  readonly text: string;
}

/** ADR-0065 point 3: why a unit was skipped, as the server says it. */
export type SkipReason = 'not-installed' | 'unknown' | 'invalid' | 'refused';

/** ADR-0065 point 3: one skipped unit: where (General, Display, Data types, Labeling or a plugin's id), the setting, why. */
export interface SkippedSetting {
  readonly where: string;
  readonly setting: string;
  readonly reason: SkipReason;
  readonly detail: string;
}

/** ADR-0065 point 3: the import's report. */
export interface ImportReport {
  readonly applied: number;
  readonly skipped: readonly SkippedSetting[];
  readonly warnings: readonly string[];
}

const REASONS: readonly SkipReason[] = ['not-installed', 'unknown', 'invalid', 'refused'];

function reportOf(value: unknown): ImportReport | null {
  if (typeof value !== 'object' || value === null) return null;
  const { applied, skipped, warnings } = value as Record<string, unknown>;
  if (typeof applied !== 'number' || !Array.isArray(skipped) || !Array.isArray(warnings)) return null;
  const skips = skipped.flatMap((s: unknown): SkippedSetting[] => {
    if (typeof s !== 'object' || s === null) return [];
    const { where, setting, reason, detail } = s as Record<string, unknown>;
    return typeof where === 'string' && typeof setting === 'string' && typeof detail === 'string'
      && REASONS.includes(reason as SkipReason) ? [{ where, setting, reason: reason as SkipReason, detail }] : [];
  });
  return { applied, skipped: skips, warnings: warnings.filter((w): w is string => typeof w === 'string') };
}

/** The file name of `Content-Disposition: attachment; filename="…"`, or null. */
function fileNameOf(header: string | null): string | null {
  const name = /filename="([^"]+)"/.exec(header ?? '')?.[1];
  return name !== undefined && /^[\w.-]+$/.test(name) ? name : null;
}
const pluginPath = (pluginId: string) => `/api/settings/plugins/${encodeURIComponent(pluginId)}`;
const dataTypePath = (dataType: string) => `/api/settings/data-types/${encodeURIComponent(dataType)}`;

function refused(message: string, problems: readonly Problem[] = []): Answer<never> {
  return { ok: false, message, problems };
}

async function problemsOf(response: Response): Promise<readonly Problem[]> {
  try {
    const body: unknown = await response.json();
    const problems = typeof body === 'object' && body !== null && 'problems' in body ? body.problems : null;
    if (!Array.isArray(problems)) return [];
    return problems.flatMap((p: unknown) => (typeof p === 'object' && p !== null && 'path' in p && 'problem' in p
      && typeof p.path === 'string' && typeof p.problem === 'string' ? [{ path: p.path, problem: p.problem }] : []));
  } catch {
    return [];
  }
}
