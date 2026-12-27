/** ADR-0074 (M12 C4): the layer file dialogs' texts and timing. */
import type { Classification } from './api.ts';

/** How often the import's job is asked for. */
export const POLL_MS = 500;

/** "1 object", "3 objects". */
export const count = (n: number, one: string, many = `${one}s`) => `${n.toLocaleString('en')} ${n === 1 ? one : many}`;

/** "NATO RESTRICTED, Other X", or "none". */
export const classifications = (list: readonly Classification[]) =>
  list.length === 0 ? 'none' : list.map((c) => `${c.policy} ${c.classification}`).join(', ');
