import type { MonitorHistory } from './api.ts';
import { bytes } from './rates.ts';

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'] as const;

const two = (n: number): string => String(n).padStart(2, '0');

/**
 * A time as a tile's small section says it, in the browser's time zone: the time alone for today, "05:47", else with its
 * day, "14 Dec 05:47", and with the year when it is another one, "14 Dec 2025 05:47" (the UXA, 2026-12-13: a full date
 * and time wrapped over two lines of an 11 rem tile).
 */
export function shortTime(millis: number, nowMillis: number): string {
  const t = new Date(millis);
  const now = new Date(nowMillis);
  const time = `${two(t.getHours())}:${two(t.getMinutes())}`;
  if (t.getFullYear() === now.getFullYear() && t.getMonth() === now.getMonth() && t.getDate() === now.getDate()) return time;
  const day = `${String(t.getDate())} ${MONTHS[t.getMonth()] ?? ''}`;
  return t.getFullYear() === now.getFullYear() ? `${day} ${time}` : `${day} ${String(t.getFullYear())} ${time}`;
}

/**
 * ADR-0073 point 11 (M12 C2): the picture tile's History section, one fact to a part, the state first (the UXA's look,
 * 2026-12-13: `monitor-tile-more`): thinning out old history off, idle, running or failed; the last run with the days
 * thinned, the events removed and the bytes freed; the oldest day not yet at its band; the next run. With the file store
 * it says that no history is kept. Undefined for a server before M12.
 *
 * @param nowMillis the snapshot's time, for {@link shortTime}
 */
export function historyLine(h: MonitorHistory | undefined, nowMillis: number): readonly string[] | undefined {
  if (h === undefined) return undefined;
  if (h.state === 'none') return ['no history kept'];
  if (h.state === 'off') return ['thinning off', 'emc2.history.thinning.enabled=false'];
  const parts: string[] = [];
  const running = h.state === 'running';
  if (running) {
    parts.push(h.thinningDay === null ? 'thinning runs' : `thinning ${h.thinningDay}`);
  } else if (h.state === 'failed') {
    parts.push('thinning failed');
    // The driver's message goes on with advice: its first sentence is enough here, as for the picture store.
    const why = (h.lastError ?? '').trim();
    const cut = why.indexOf('. ');
    if (why !== '') parts.push(cut < 0 ? why : why.slice(0, cut));
  } else {
    parts.push('thinning idle');
  }
  if (h.lastRunStartedMillis === null) {
    parts.push('no run yet');
  } else {
    parts.push(`${running ? 'since' : 'last run'} ${shortTime(h.lastRunStartedMillis, nowMillis)}`);
    parts.push(`${String(h.partitionsThinned)} ${h.partitionsThinned === 1 ? 'day' : 'days'} thinned`);
    parts.push(`${String(h.rowsRemoved)} ${h.rowsRemoved === 1 ? 'event' : 'events'} removed`);
    // A new table can be a page larger than the old one: never below 0.
    parts.push(`${bytes(Math.max(0, h.bytesFreed))} freed`);
  }
  if (h.oldestDayNotAtBand !== null) parts.push(`oldest day not at its band ${h.oldestDayNotAtBand}`);
  if (h.nextRunMillis !== null) parts.push(`next run ${shortTime(h.nextRunMillis, nowMillis)}`);
  return parts;
}
