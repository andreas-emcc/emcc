/**
 * ADR-0074 (M12 C4): the server's layer file endpoints (`LayerFilesController`). Every answer is `{ ok, value }` or
 * `{ ok: false, message, problems }`; the server checks the rights, the file and the limits.
 */

/** A problem of a refused file: where in it, and what. */
export interface Problem {
  readonly path: string;
  readonly problem: string;
}

/** The highest classification of one labelling policy. */
export interface Classification {
  readonly policy: string;
  readonly classification: string;
}

export interface ExportSummary {
  readonly name: string;
  readonly fileName: string;
  readonly objects: number;
  readonly highestClassification: readonly Classification[];
}

export interface ImportPreview {
  readonly layerName: string;
  readonly objects: number;
  readonly highestClassification: readonly Classification[];
  readonly warnings: readonly string[];
  readonly copy: { readonly refusal: string | null; readonly externalRefsDropped: number };
  readonly keepIds: {
    readonly refusal: string | null;
    readonly otherLayersIds: readonly string[];
    readonly hiddenIds: number;
    readonly layerExists: boolean;
    readonly created: number;
    readonly changed: number;
    readonly unchanged: number;
    readonly removed: number;
    readonly externalRefsDropped: number;
  };
}

export type ImportMode = 'copy' | 'keep-ids';

export interface ImportJob {
  readonly job: string;
  readonly state: 'running' | 'done' | 'failed';
  readonly mode: ImportMode;
  readonly layerId: string;
  readonly total: number;
  readonly applied: number;
  readonly created: number;
  readonly updated: number;
  readonly deleted: number;
  readonly message: string | null;
}

export type Answer<T> =
  | { readonly ok: true; readonly value: T }
  | {
      readonly ok: false;
      readonly message: string;
      readonly problems: readonly Problem[];
      readonly count: number;
      /** SEC-062: the check stopped at its limit of problems, so there may be more than {@link count}. */
      readonly more?: boolean;
    };

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

const MESSAGES: Readonly<Record<number, string>> = {
  400: 'The file was refused; nothing was changed.',
  401: 'You are not logged in.',
  403: 'The server refused the request.',
  404: 'The layer is not there, or you may not see it.',
  409: 'This import cannot be made.',
  413: 'The file is too large.',
  429: 'An import is running already.',
};

export class LayerFilesApi {
  private readonly doFetch: typeof fetch;

  constructor(doFetch?: typeof fetch) {
    // Not stored as `fetch` itself: called as a method of this object, the browser's fetch throws.
    this.doFetch = doFetch ?? ((input, init) => fetch(input, init));
  }

  summary(layerId: string): Promise<Answer<ExportSummary>> {
    return this.json(`/api/layers/${encodeURIComponent(layerId)}/export/summary`, { method: 'GET' });
  }

  /** The file as the server wrote it. */
  async file(layerId: string): Promise<Answer<Blob>> {
    try {
      const response = await this.doFetch(`/api/layers/${encodeURIComponent(layerId)}/export`, { method: 'GET' });
      if (!response.ok) return await refusal(response);
      return { ok: true, value: await response.blob() };
    } catch {
      return unreachable();
    }
  }

  check(file: Blob, workspace: string): Promise<Answer<ImportPreview>> {
    return this.json(`/api/layers/import/check?workspace=${encodeURIComponent(workspace)}`, post(file));
  }

  start(file: Blob, workspace: string, mode: ImportMode): Promise<Answer<{ readonly job: string; readonly changes: number }>> {
    return this.json(`/api/layers/import?workspace=${encodeURIComponent(workspace)}&mode=${mode}`, post(file));
  }

  job(job: string): Promise<Answer<ImportJob>> {
    return this.json(`/api/layers/import/${encodeURIComponent(job)}`, { method: 'GET' });
  }

  private async json<T>(path: string, init: RequestInit): Promise<Answer<T>> {
    try {
      const response = await this.doFetch(path, init);
      if (!response.ok) return await refusal(response);
      const body: unknown = await response.json();
      return isObject(body) ? { ok: true, value: body as T } : { ok: false, message: 'The server sent an answer this page cannot read.', problems: [], count: 0 };
    } catch {
      return unreachable();
    }
  }
}

const post = (file: Blob): RequestInit => ({ method: 'POST', headers: { 'Content-Type': 'application/json' }, body: file });

function unreachable(): Answer<never> {
  return { ok: false, message: 'The server cannot be reached.', problems: [], count: 0 };
}

/** The server's problems, with the status's message; a single problem is the message itself. */
async function refusal(response: Response): Promise<Answer<never>> {
  let problems: Problem[] = [];
  let count = 0;
  let more = false;
  try {
    const body: unknown = await response.json();
    if (isObject(body) && Array.isArray(body.problems)) {
      problems = body.problems.flatMap((p: unknown) => (isObject(p) && typeof p.path === 'string' && typeof p.problem === 'string'
        ? [{ path: p.path, problem: p.problem }] : []));
      count = typeof body.count === 'number' ? body.count : problems.length;
      more = body.more === true;
    }
  } catch {
    // no body: the status's message alone
  }
  const fallback = MESSAGES[response.status] ?? `The server answered ${String(response.status)}.`;
  if (response.status !== 400 && problems.length === 1 && problems[0] !== undefined) {
    return { ok: false, message: sentence(problems[0].problem), problems: [], count: 0 };
  }
  return { ok: false, message: fallback, problems, count, more };
}

/** The server's text as a sentence: a capital first, a full stop last. */
export function sentence(text: string): string {
  const t = text.trim();
  if (t === '') return t;
  return t.charAt(0).toUpperCase() + t.slice(1) + (/[.!?]$/.test(t) ? '' : '.');
}
