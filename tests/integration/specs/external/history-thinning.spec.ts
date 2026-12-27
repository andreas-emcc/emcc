// Quick run: @persistence @plugin-cot
// Quick run of this file alone (needs the ESA's PostgreSQL with PostGIS, E1, running):
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'
//   node tests/integration/run.mjs --skip-build -- specs/external/history-thinning.spec.ts
import { expect, test } from '@playwright/test';
import { existsSync, readFileSync } from 'node:fs';
import { setLinks } from '../../lib/cot';
import { externalMissing } from '../../lib/external.mjs';
import { createLayer, createSymbol, createSymbols, LiveClient } from '../../lib/live.mjs';
import { fileStoreOnly, stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import { installPlugins } from '../../lib/plugins.mjs';
import {
  dayPartition as partitionName,
  dropSchema,
  makeDayPartition as makeDay,
  newSchema,
  pictureArgs,
  postgresCredentials,
  postgresCredentialsFile,
  reachable,
  removePictureCredentials,
  sql,
  utcDay,
} from '../../lib/postgres.mjs';
import { cotEvent, startTakDouble } from '../../lib/tak-double.mjs';

// Its servers have stores of the test's own: under run.mjs --picture-store postgresql (T2) they keep them.
fileStoreOnly();

// M12 T2: thinning out old history (ADR-0073; the CDA-history session's C2, server/docs/history-thinning.md), in a
// running server against the ESA's E1, each test in a schema of its own, dropped at its end.
//   - Days made old are thinned to their bands (1d: 10 s, 7d: 1 min, 30d: 10 min): creates, deletes, other changes,
//     users' moves and each object's first and last move are kept, one move per interval of those no user made, as
//     ADR-0073 point 2 says; today's partition is not touched; the record and the Monitor say what was done.
//   - A large day: a run stopped halfway by the server's stop leaves the day whole; the next start's run drops the
//     half-made copy and thins the day, while the picture and writes go on.
// "Made old": the server writes the events today; with the server stopped, the test copies them into the partition
// of an older UTC day, made with the store's own statement (PostgresPictureStore.dayPartitionSql), shifted by whole
// days, so each event keeps its time of day and so its interval. The large day's rows are copies of one move the
// cot plugin made, for 300 objects. A night's run is started by setting emc2.history.thinning.at to the server's
// current minute (the window is open: CDA-history's handover, "For others").
// The upgrade from M11 leaving thinning off is in specs/release/upgrade.spec.ts (the PostgreSQL test).

test.describe.configure({ timeout: 600_000 });

const E1 = postgresCredentialsFile !== '' && existsSync(postgresCredentialsFile) ? postgresCredentials() : null;

test.beforeEach(async () => {
  test.skip(E1 === null, `${externalMissing('the ESA\'s PostgreSQL credentials (E1)', postgresCredentialsFile)}`);
  test.skip(!(await reachable(E1!.host, E1!.port)), `the ESA's PostgreSQL (E1) does not answer on ${E1!.host}:${E1!.port}: start it with node external/postgres/start.mjs`);
});

const DAY_MS = 86_400_000;

type History = {
  state: string;
  lastRunStartedMillis: number | null;
  lastRunEndedMillis: number | null;
  partitionsThinned: number;
  rowsRemoved: number;
  bytesFreed: number;
  oldestDayNotAtBand: string | null;
  nextRunMillis: number | null;
  lastError: string | null;
  thinningDay: string | null;
};

async function monitor(server: OwnServer): Promise<{ history: History; picture: { state: string; backlog: number; lastError: string | null } }> {
  const response = await fetch(`${server.baseUrl}/api/monitor`);
  expect(response.status, 'GET /api/monitor').toBe(200);
  const core = (await response.json()).core;
  return { history: core.history, picture: core.picture };
}

/** HH:mm of the server's clock (this computer's time zone, the server's): `minutesAhead` from now. */
function clockAt(minutesAhead: number): string {
  const t = new Date(Date.now() + minutesAhead * 60_000);
  return `${String(t.getHours()).padStart(2, '0')}:${String(t.getMinutes()).padStart(2, '0')}`;
}

/** The server's arguments: the picture in `schema`, the night's run at `at`. */
function args(dataDir: string, schema: string, at: string): string[] {
  return [...pictureArgs(dataDir, { schema }), `--emc2.history.thinning.at=${at}`];
}

/** A row of the event table: `op` C, U or D, `entity` L or O (PostgresPictureStore.insertEvents). */
type Row = { seq: number; epoch: number; id: string; op: string; entity: string; moveOnly: boolean; byUser: boolean };

/** A day partition's rows: the columns the rule reads (ADR-0073 point 2), the time in seconds since 1970 with microseconds. */
function rowsOf(schema: string, day: string): Row[] {
  return sql(
    `select seq, extract(epoch from at), id, op, entity, move_only, (meta -> 'by' ->> 'user') is not null from ${partitionName(schema, day)} order by seq, at`,
  ).map(([seq, epoch, id, op, entity, moveOnly, byUser]) => ({ seq: Number(seq), epoch: Number(epoch), id, op, entity, moveOnly: moveOnly === 't', byUser: byUser === 't' }));
}

const key = (r: Row) => `${r.seq}@${r.epoch}`;

/**
 * The rows the rule keeps (ADR-0073 point 2; the design note's section 1): every row but the moves no user made; of
 * those, the first of each object in each interval counted from midnight UTC; and each object's first and last move.
 */
function kept(rows: Row[], intervalSeconds: number): Set<string> {
  const order = (a: Row, b: Row) => a.epoch - b.epoch || a.seq - b.seq;
  const keep = new Set<string>();
  const byObject = new Map<string, Row[]>();
  for (const r of rows) {
    if (!(r.moveOnly && !r.byUser)) keep.add(key(r));
    if (r.moveOnly) byObject.set(r.id, [...(byObject.get(r.id) ?? []), r]);
  }
  for (const moves of byObject.values()) {
    moves.sort(order);
    keep.add(key(moves[0]));
    keep.add(key(moves.at(-1)!));
    const seen = new Set<string>();
    for (const r of moves.filter((m) => !m.byUser)) {
      const bucket = `${Math.floor(r.epoch / 86_400)}/${Math.floor((r.epoch % 86_400) / intervalSeconds)}`;
      if (!seen.has(bucket)) keep.add(key(r));
      seen.add(bucket);
    }
  }
  return keep;
}

function record(schema: string): Array<{ day: string; interval: number; before: number; after: number }> {
  return sql(`select day, interval_seconds, rows_before, rows_after from ${schema}.history_thinning order by day`).map(([day, interval, before, after]) => ({
    day,
    interval: Number(interval),
    before: Number(before),
    after: Number(after),
  }));
}

function storedSequence(schema: string): number {
  return Number(sql(`select sequence_no from ${schema}.store_state`)[0][0]);
}

/** Waits until the database holds every change up to `sequence` and the Monitor's picture store is OK with nothing waiting. */
async function written(server: OwnServer, schema: string, sequence: number): Promise<void> {
  await expect.poll(() => storedSequence(schema), { timeout: 30_000, intervals: [500], message: `the database holds sequence ${sequence}` }).toBeGreaterThanOrEqual(sequence);
  await expect.poll(async () => {
    const p = (await monitor(server)).picture;
    return `${p.state} ${p.backlog}`;
  }, { timeout: 10_000, message: 'the picture store: OK, nothing waiting' }).toBe('OK 0');
}

const logOf = (server: OwnServer) => readFileSync(server.logFile, 'utf8');

/** Waits for a line of the server's log. */
async function logged(server: OwnServer, line: RegExp, timeout: number, message: string): Promise<string> {
  await expect.poll(() => line.test(logOf(server)), { timeout, intervals: [500], message }).toBe(true);
  return logOf(server).match(line)![0];
}

/** An update that moves `entityId` (made as createSymbol's `index`): a user's move, latitude ≠ longitude. */
function moved(layerId: string, entityId: string, index: number, step: number) {
  const r = createSymbol(layerId, index, { name: `ITA T2 ${index}` });
  return { ...r, operation: 'update', entityId, data: { ...r.data, geometry: { type: 'Point', coordinates: [17.3 + step / 1000, 62.39 + index / 100] } } };
}

test('days made old are thinned to their bands: creates, deletes, other changes, users\' moves and each object\'s first and last move kept, one move per interval of those no user made; today untouched; the record and the Monitor (M12 T2, ADR-0073 points 2 to 6 and 11)', async ({}, testInfo) => {
  const note = (type: string, description: string) => testInfo.annotations.push({ type, description });
  const schema = newSchema();
  const double = await startTakDouble();
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      installPlugins(folders.pluginsDir, { only: ['cot'] });
      try {
        // 1. Today: 90 s of history, the window closed (the night's run six hours ahead).
        let server = await start(args(folders.dataDir, schema, clockAt(360)));
        expect((await monitor(server)).history.state, 'thinning on, waiting for its night').toBe('idle');
        const firstSeq = storedSequence(schema);
        const live = await LiveClient.open(server.baseUrl);
        await live.subscribe();
        const layer = createLayer('ITA T2 users');
        expect((await live.change(layer)).outcome).toBe('applied');
        const mine = await createSymbols(live, layer.entityId, 3);
        await setLinks(server, [{ name: 'ita-t2', port: double.port, targetLayer: { name: 'ITA T2 cot' } }]);
        await double.waitForConnections(1);
        const uids = ['ita-t2-a', 'ita-t2-b', 'ita-t2-c'];
        let last = 0;
        for (let s = 0; s < 90; s++) {
          const tick = Date.now();
          // Moves no user made: the cot plugin's, once a second per track. At 45 s one track's callsign changes: another change.
          double.sendRaw(uids.map((uid, i) => cotEvent({ uid, lon: 17.2 + s / 2000 + i / 100, lat: 62.4 + s / 3000, callsign: s >= 45 && i === 1 ? 'ITA T2 renamed' : `ITA T2 ${uid}` })).join(''));
          // Users' moves, every 3 s; a user's other change at 30 s; a delete at 60 s.
          if (s % 3 === 0) last = Math.max(last, (await live.change(moved(layer.entityId, mine[0].entityId, 0, s))).event.sequenceNo);
          if (s === 30) last = Math.max(last, (await live.change({ ...createSymbol(layer.entityId, 1, { name: 'ITA T2 renamed by a user' }), operation: 'update', entityId: mine[1].entityId })).event.sequenceNo);
          if (s === 60) last = Math.max(last, (await live.change({ requestId: crypto.randomUUID(), entityType: 'object', operation: 'delete', entityId: mine[2].entityId, source: { plugin: 'ita-test' } })).event.sequenceNo);
          await new Promise((r) => setTimeout(r, Math.max(0, 1_000 - (Date.now() - tick))));
        }
        // The last CoT events applied, then written.
        await expect.poll(() => live.events.filter((e: { by?: { plugin?: string } }) => e.by?.plugin === 'cot').length, { timeout: 30_000, message: 'the cot plugin\'s changes' }).toBeGreaterThanOrEqual(3 * 85);
        last = Math.max(last, live.sequenceOf('all'));
        await live.close();
        await written(server, schema, last);
        await stopOwnServer(server);

        // 2. Made old: today's rows copied into three older days, shifted by whole days.
        const today = sql(`select seq, extract(epoch from at) from ${schema}.events where seq > ${firstSeq} order by seq`).map(([seq, epoch]) => ({ seq: Number(seq), ms: Number(epoch) * 1000 }));
        const todayDays = [...new Set(today.map((r) => utcDay(r.ms)))];
        expect(todayDays.length, `the history recorded within one UTC day (${todayDays.join(', ')}); run again after 00:02 UTC`).toBe(1);
        const ages = [
          { days: 3, interval: 10 },
          { days: 10, interval: 60 },
          { days: 40, interval: 600 },
        ];
        const days = ages.map((a) => ({ ...a, day: utcDay(today[0].ms - a.days * DAY_MS) }));
        for (const d of days) {
          makeDay(schema, d.day);
          sql(`insert into ${schema}.events (seq, at, entity, op, id, version, move_only, meta, state) select seq, at - interval '${d.days} days', entity, op, id, version, move_only, meta, state from ${schema}.events where seq > ${firstSeq} and at >= '${todayDays[0]}T00:00:00Z'`);
        }
        const before = days.map((d) => rowsOf(schema, d.day));
        const todayBefore = rowsOf(schema, todayDays[0]);
        const sample = before[0];
        const users = sample.filter((r) => r.moveOnly && r.byUser).length;
        const noUser = sample.filter((r) => r.moveOnly && !r.byUser).length;
        const others = sample.filter((r) => !r.moveOnly).length;
        note('a day made old', `${sample.length} events: ${noUser} moves no user made, ${users} users' moves, ${others} others (creates, a delete, other changes, the layer)`);
        expect(noUser, 'the cot plugin\'s moves were stored as moves no user made').toBeGreaterThanOrEqual(3 * 80);
        expect(users, 'the users\' moves').toBeGreaterThanOrEqual(25);
        expect(sample.some((r) => r.op === 'D'), 'a delete').toBe(true);
        expect(sample.filter((r) => !r.moveOnly && r.op === 'U').length, 'other changes (a rename by a user, a callsign from cot)').toBeGreaterThanOrEqual(2);
        const expected = days.map((d, i) => kept(before[i], d.interval));

        // 3. The night's run: the window open now.
        server = await start(args(folders.dataDir, schema, clockAt(0)));
        await logged(server, /Thinning out old history: tonight's run is done: [^\r\n]*/, 90_000, 'the night\'s run is done');
        note('the run', logOf(server).match(/Thinning out old history: tonight's run is done: [^\r\n]*/)![0]);
        for (const [i, d] of days.entries()) {
          const after = rowsOf(schema, d.day);
          const keys = new Set(after.map(key));
          note(`${d.day}, ${d.days} days old`, `${before[i].length} events, ${after.length} kept at one move per ${d.interval} s`);
          expect([...keys].sort(), `${d.day}: the events kept`).toEqual([...expected[i]].sort());
          expect(after.length, `${d.day}: moves were removed`).toBeLessThan(before[i].length);
          for (const r of before[i].filter((r) => !(r.moveOnly && !r.byUser))) expect(keys.has(key(r)), `${d.day}: kept ${r.op} ${r.entity} ${r.seq}`).toBe(true);
        }
        expect(rowsOf(schema, todayDays[0]), 'today\'s partition, untouched').toEqual(todayBefore);
        expect(record(schema), 'the record: one row per day, at its band').toEqual(
          days.map((d, i) => ({ day: d.day, interval: d.interval, before: before[i].length, after: expected[i].size })).sort((a, b) => a.day.localeCompare(b.day)),
        );
        const { history } = await monitor(server);
        note('the Monitor', JSON.stringify(history));
        expect(history, 'the Monitor\'s core.history').toMatchObject({
          state: 'idle',
          partitionsThinned: 3,
          rowsRemoved: days.reduce((n, _d, i) => n + before[i].length - expected[i].size, 0),
          oldestDayNotAtBand: null,
          lastError: null,
          thinningDay: null,
        });
        expect(history.lastRunEndedMillis, 'the run ended').not.toBeNull();
        await stopOwnServer(server);
      } finally {
        removePictureCredentials(folders.dataDir);
      }
    });
  } finally {
    await double.close();
    dropSchema(schema);
  }
});

test('a large day: the server stopped during its copy leaves it whole; the next start\'s run drops the half-made copy and thins it while the picture and writes go on (M12 T2, ADR-0073 points 6 and 7)', async ({}, testInfo) => {
  const note = (type: string, description: string) => testInfo.annotations.push({ type, description });
  const schema = newSchema();
  const double = await startTakDouble();
  const OBJECTS = 300;
  const MOVES = 1_000;
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      installPlugins(folders.pluginsDir, { only: ['cot'] });
      try {
        // 1. One move the cot plugin made, as the template of the large day's rows.
        let server = await start(args(folders.dataDir, schema, clockAt(360)));
        await setLinks(server, [{ name: 'ita-t2', port: double.port, targetLayer: { name: 'ITA T2 cot' } }]);
        await double.waitForConnections(1);
        // A second apart, as a track's reports come (the cot plugin applies the last of a quick burst).
        const moves = () => Number(sql(`select count(*) from ${schema}.events where move_only and (meta -> 'by' ->> 'user') is null`)[0][0]);
        for (let s = 0; s < 30 && moves() === 0; s++) {
          double.sendRaw(cotEvent({ uid: 'ita-t2-big', lon: 17.2 + s / 1000, lat: 62.4 + s / 2000, callsign: 'ITA T2 big' }));
          await new Promise((r) => setTimeout(r, 1_000));
        }
        expect(moves(), 'the cot plugin\'s move, written').toBeGreaterThanOrEqual(1);
        await stopOwnServer(server);

        // 2. The large day, three days old: 300 objects, 1 000 moves each, 0.25 s apart.
        const day = utcDay(Date.now() - 3 * DAY_MS);
        makeDay(schema, day);
        sql(
          `insert into ${schema}.events (seq, at, entity, op, id, version, move_only, meta, state) ` +
            `select 10000000 + o * 10000 + i, '${day}T01:00:00Z'::timestamptz + i * interval '250 milliseconds', t.entity, t.op, md5('ita-t2-' || o)::uuid, t.version + i, true, t.meta, t.state ` +
            `from (select * from ${schema}.events where move_only and (meta -> 'by' ->> 'user') is null limit 1) t, generate_series(1, ${OBJECTS}) o, generate_series(1, ${MOVES}) i`,
        );
        const fingerprint = () => sql(`select count(*), md5(string_agg(seq::text || ' ' || at::text || ' ' || id::text, ',' order by seq)) from ${partitionName(schema, day)}`)[0];
        const whole = fingerprint();
        expect(Number(whole[0]), 'the large day').toBe(OBJECTS * MOVES);
        // Per object: 1 000 moves over 250 s from 01:00:00.25 UTC, so 26 intervals of 10 s (the first from 01:00:00.25,
        // then 01:00:10 to 01:04:10), the last move (01:04:10) the first of its interval.
        const expectedPerObject = 26;

        // 3. The run starts; the server is stopped while the day is copied.
        server = await start(args(folders.dataDir, schema, clockAt(0)));
        let seen: History | undefined;
        await expect.poll(async () => {
          seen = (await monitor(server)).history;
          return seen.thinningDay;
        }, { timeout: 60_000, intervals: [100], message: 'the day being copied' }).toBe(day);
        note('stopped during the copy', JSON.stringify(seen));
        await stopOwnServer(server);
        expect(logOf(server), 'the stop during a run, in the log').toMatch(/Thinning out old history: the run stops with the server; a half-made copy is dropped by the next run/);
        expect(fingerprint(), 'the day, whole: the same rows').toEqual(whole);
        expect(record(schema), 'no day recorded').toEqual([]);
        const leftCopy = sql(`select count(*) from pg_tables where schemaname = '${schema}' and tablename like '%\\_thin'`)[0][0];
        note('the half-made copy left', leftCopy);

        // 4. The next start's run, with a user's writes and readers going on.
        server = await start(args(folders.dataDir, schema, clockAt(0)));
        const live = await LiveClient.open(server.baseUrl);
        await live.subscribe();
        const layer = createLayer('ITA T2 writes');
        expect((await live.change(layer)).outcome).toBe('applied');
        const [symbol] = await createSymbols(live, layer.entityId, 1);
        const done = /Thinning out old history: tonight's run is done: [^\r\n]*/;
        const latencies: number[] = [];
        let step = 0;
        let last = 0;
        let reads = 0;
        while (!done.test(logOf(server)) && step < 1_200) {
          const t0 = Date.now();
          const outcome = await live.change(moved(layer.entityId, symbol.entityId, 0, ++step));
          latencies.push(Date.now() - t0);
          expect(outcome.outcome, `write ${step} during the run`).toBe('applied');
          last = outcome.event.sequenceNo;
          if (step % 10 === 0) {
            const reader = await LiveClient.open(server.baseUrl);
            const snapshot = await reader.subscribe(30_000);
            await reader.close();
            expect(snapshot.objects.some((o: { id: string }) => o.id === symbol.entityId), 'a new reader gets the picture').toBe(true);
            reads++;
          }
          await new Promise((r) => setTimeout(r, 100));
        }
        await live.close();
        note('the run', logOf(server).match(done)?.[0] ?? 'not done');
        note('writes during the run', `${latencies.length} moves, the longest ${Math.max(...latencies)} ms; ${reads} new readers`);
        expect(done.test(logOf(server)), 'the run is done').toBe(true);
        if (Number(leftCopy) > 0) expect(logOf(server), 'the half-made copy dropped').toMatch(/Thinning out old history: dropped [^\r\n]* that a stopped run left; their days are whole/);
        await written(server, schema, last);
        expect(Math.max(...latencies), 'no write waited long').toBeLessThan(5_000);
        expect(Number(fingerprint()[0]), 'the large day, thinned to one move per 10 s').toBe(OBJECTS * expectedPerObject);
        expect(record(schema), 'the record').toEqual([{ day, interval: 10, before: OBJECTS * MOVES, after: OBJECTS * expectedPerObject }]);
        expect(sql(`select count(*) from pg_tables where schemaname = '${schema}' and tablename like '%\\_thin'`)[0][0], 'no copy left').toBe('0');
        const { history, picture } = await monitor(server);
        note('the Monitor', JSON.stringify({ history, picture }));
        expect(history).toMatchObject({ state: 'idle', partitionsThinned: 1, rowsRemoved: OBJECTS * (MOVES - expectedPerObject), lastError: null });
        expect(picture.lastError, 'the picture store: no failed write').toBeNull();
        await stopOwnServer(server);
      } finally {
        removePictureCredentials(folders.dataDir);
      }
    });
  } finally {
    await double.close();
    dropSchema(schema);
  }
});
