import { describe, expect, it } from 'vitest';
import type { MonitorHistory } from './api.ts';
import { historyLine, shortTime } from './history.ts';

// Local times: the tile shows the browser's time zone.
const NOW = new Date(2026, 11, 13, 9, 5, 0).getTime();
const TODAY = new Date(2026, 11, 13, 2, 0, 0).getTime();
const NEXT = new Date(2026, 11, 14, 5, 47, 0).getTime();

const idle: MonitorHistory = {
  state: 'idle', lastRunStartedMillis: null, lastRunEndedMillis: null, partitionsThinned: 0, rowsRemoved: 0, bytesFreed: 0,
  oldestDayNotAtBand: null, nextRunMillis: NEXT, lastError: null, thinningDay: null,
};

describe('a time in a tile\'s small section', () => {
  it('is the time alone for today, with the day otherwise, and with the year for another year', () => {
    expect(shortTime(TODAY, NOW)).toBe('02:00');
    expect(shortTime(new Date(2026, 11, 13, 0, 0, 0).getTime(), NOW)).toBe('00:00');
    expect(shortTime(new Date(2026, 11, 13, 21, 30, 0).getTime(), NOW)).toBe('21:30'); // later today
    expect(shortTime(new Date(2026, 11, 13, 23, 59, 0).getTime(), NOW)).toBe('23:59');
    expect(shortTime(NEXT, NOW)).toBe('14 Dec 05:47');
    expect(shortTime(new Date(2026, 11, 12, 23, 59, 0).getTime(), NOW)).toBe('12 Dec 23:59');
    expect(shortTime(new Date(2026, 0, 13, 9, 5, 0).getTime(), NOW)).toBe('13 Jan 09:05');
    expect(shortTime(new Date(2025, 11, 13, 9, 5, 0).getTime(), NOW)).toBe('13 Dec 2025 09:05');
    expect(shortTime(new Date(2027, 0, 1, 0, 0, 0).getTime(), NOW)).toBe('1 Jan 2027 00:00');
  });

  it('names each month', () => {
    const months = Array.from({ length: 12 }, (_, month) => shortTime(new Date(2025, month, 5, 12, 0, 0).getTime(), NOW).split(' ')[1]);
    expect(months).toEqual(['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec']);
  });
});

describe('the History section of the picture tile (ADR-0073 point 11)', () => {
  it('is absent for a server before M12', () => {
    expect(historyLine(undefined, NOW)).toBeUndefined();
  });

  it('says that no history is kept with the file store, and that thinning is off with its key', () => {
    expect(historyLine({ ...idle, state: 'none', nextRunMillis: null }, NOW)).toEqual(['no history kept']);
    expect(historyLine({ ...idle, state: 'off', nextRunMillis: null }, NOW)).toEqual(['thinning off', 'emc2.history.thinning.enabled=false']);
  });

  it('has the state first, then one fact to a part: the last run, what it did, the next run', () => {
    expect(historyLine(idle, NOW)).toEqual(['thinning idle', 'no run yet', 'next run 14 Dec 05:47']);
    expect(historyLine({ ...idle, lastRunStartedMillis: TODAY, lastRunEndedMillis: TODAY + 420_000, partitionsThinned: 3, rowsRemoved: 86_300,
      bytesFreed: 512 * 1024 * 1024 }, NOW))
      .toEqual(['thinning idle', 'last run 02:00', '3 days thinned', '86300 events removed', '512 MiB freed', 'next run 14 Dec 05:47']);
    expect(historyLine({ ...idle, lastRunStartedMillis: TODAY, lastRunEndedMillis: TODAY, partitionsThinned: 1, rowsRemoved: 1, bytesFreed: -8192 }, NOW))
      .toEqual(['thinning idle', 'last run 02:00', '1 day thinned', '1 event removed', '0 B freed', 'next run 14 Dec 05:47']);
  });

  it('names the oldest day that is not at its band', () => {
    expect(historyLine({ ...idle, oldestDayNotAtBand: '2026-12-01' }, NOW))
      .toEqual(['thinning idle', 'no run yet', 'oldest day not at its band 2026-12-01', 'next run 14 Dec 05:47']);
  });

  it('shows the day a running run copies and what it did so far', () => {
    expect(historyLine({ ...idle, state: 'running', lastRunStartedMillis: TODAY, partitionsThinned: 2, rowsRemoved: 5000, bytesFreed: 4096,
      thinningDay: '2026-12-10', oldestDayNotAtBand: '2026-12-10' }, NOW))
      .toEqual(['thinning 2026-12-10', 'since 02:00', '2 days thinned', '5000 events removed', '4.0 KiB freed',
        'oldest day not at its band 2026-12-10', 'next run 14 Dec 05:47']);
    expect(historyLine({ ...idle, state: 'running', lastRunStartedMillis: TODAY }, NOW)?.slice(0, 2)).toEqual(['thinning runs', 'since 02:00']);
    // a run whose start is not known yet: no figures to show
    expect(historyLine({ ...idle, state: 'running', thinningDay: '2026-12-10' }, NOW)).toEqual(['thinning 2026-12-10', 'no run yet', 'next run 14 Dec 05:47']);
  });

  it('shows why the last run failed, by the first sentence of the error, as a part of its own', () => {
    expect(historyLine({ ...idle, state: 'failed', lastRunStartedMillis: TODAY, lastRunEndedMillis: TODAY + 1000,
      lastError: 'PSQLException: Connection to 127.0.0.1:5432 refused. Check that the hostname and port are correct.' }, NOW))
      .toEqual(['thinning failed', 'PSQLException: Connection to 127.0.0.1:5432 refused', 'last run 02:00', '0 days thinned',
        '0 events removed', '0 B freed', 'next run 14 Dec 05:47']);
    expect(historyLine({ ...idle, state: 'failed', lastError: null }, NOW)?.slice(0, 2)).toEqual(['thinning failed', 'no run yet']);
    expect(historyLine({ ...idle, state: 'failed', lastError: '  ' }, NOW)?.slice(0, 2)).toEqual(['thinning failed', 'no run yet']); // no empty part
  });

  it('never repeats a part: each is a key of its line', () => {
    const parts = historyLine({ ...idle, state: 'failed', lastRunStartedMillis: TODAY, lastError: 'x', oldestDayNotAtBand: '2026-12-01' }, NOW) ?? [];
    expect(new Set(parts).size).toBe(parts.length);
  });
});
