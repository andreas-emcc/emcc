// Quick run: @persistence @live
// Quick run of this file alone (needs the ESA's PostgreSQL with PostGIS, E1, running):
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'
//   node tests/integration/run.mjs --skip-build -- specs/external/postgres-picture.spec.ts
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type Browser } from '@playwright/test';
import { externalMissing } from '../../lib/external.mjs';
import { createLayer, createSymbol, createSymbols, LiveClient } from '../../lib/live.mjs';
import { fileStoreOnly, stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import {
  dropSchema,
  newSchema,
  pictureArgs,
  postgresCredentials,
  postgresCredentialsFile,
  reachable,
  removePictureCredentials,
  sql,
  startRelay,
} from '../../lib/postgres.mjs';

// A test of the file store (its own stores, the default file store included): its servers stay on it under run.mjs --picture-store postgresql (T2).
fileStoreOnly();

// The picture in PostgreSQL with PostGIS (M11 T1; ADR-0068, the CDA's C2 to C4), against the ESA's E1 (its sheet:
// external/postgres/README.md). Each test has a schema of its own (emc2.picture.postgresql.schema), dropped at its end.
// The database "goes away" through a TCP relay of the test's own between the server and E1, cut and restored, so E1
// keeps running (the ITA stops no service it did not start):
//   - a restart keeps the picture (a clean stop and a hard kill), the copy in at the first start against an empty
//     schema (the file store left as it was), and the copy back into an empty file store (point 5, C3);
//   - the database away and back: changes go on in memory with the Monitor's picture store DEGRADED, past max-away
//     UNAVAILABLE and saved changes refused with STORE_UNAVAILABLE, then written once it is back, nothing lost (C4);
//   - STORE_UNAVAILABLE past max-backlog (C4);
//   - a start refused while the database cannot be reached, saying why (point 3);
//   - a run with no database at all: the file store, and no JDBC driver loaded (points 2 and 3, C2).

test.describe.configure({ timeout: 300_000 });

type Snapshot = Awaited<ReturnType<LiveClient['subscribe']>>;
type Entity = { id: string } & Record<string, unknown>;
type Picture = {
  store: string;
  state: string;
  backlog: number;
  lastWrittenMillis: number | null;
  lastWriteMillis: number;
  awaySinceMillis: number | null;
  lastError: string | null;
  maxBacklog: number;
  maxAwaySeconds: number;
};

const E1 = postgresCredentialsFile !== '' && existsSync(postgresCredentialsFile) ? postgresCredentials() : null;

test.beforeEach(async () => {
  lastSequence = 0;
  test.skip(E1 === null, `${externalMissing('the ESA\'s PostgreSQL credentials (E1)', postgresCredentialsFile)}`);
  test.skip(!(await reachable(E1!.host, E1!.port)), `the ESA's PostgreSQL (E1) does not answer on ${E1!.host}:${E1!.port}: start it with node external/postgres/start.mjs`);
});

async function picture(server: OwnServer): Promise<Picture> {
  const response = await fetch(`${server.baseUrl}/api/monitor`);
  expect(response.status, 'GET /api/monitor').toBe(200);
  return (await response.json()).core.picture as Picture;
}

async function snapshotOf(server: OwnServer): Promise<Snapshot> {
  const client = await LiveClient.open(server.baseUrl);
  try {
    return await client.subscribe(30_000);
  } finally {
    await client.close();
  }
}

function byId(entities: Entity[]): Entity[] {
  return [...entities].sort((a, b) => a.id.localeCompare(b.id));
}

/** The picture as a restart must give it back: the layers and objects, each whole, and the sequence number. */
function pictureOf(snapshot: Snapshot) {
  return { layers: byId(snapshot.layers), objects: byId(snapshot.objects), sequenceNo: snapshot.sequenceNo };
}

/** The sequence number of the last change applied (`applied`, `created`): `written` waits until the database holds it. */
let lastSequence = 0;

function changed(sequenceNo: number): void {
  lastSequence = Math.max(lastSequence, sequenceNo);
}

/** The last sequence number the database's store_state holds (written in the same transaction as the changes). */
function storedSequence(schema: string): number {
  return Number(sql(`SELECT sequence_no FROM ${schema}.store_state`)[0][0]);
}

/** Waits until the database holds every change applied so far, and the Monitor says OK with no backlog. */
async function written(server: OwnServer, schema: string): Promise<Picture> {
  await expect.poll(() => storedSequence(schema), { timeout: 30_000, intervals: [500], message: `the database holds sequence ${lastSequence}` }).toBeGreaterThanOrEqual(lastSequence);
  let last: Picture | undefined;
  await expect.poll(async () => {
    last = await picture(server);
    return `${last.state} ${last.backlog}`;
  }, { timeout: 10_000, message: 'the Monitor: OK, nothing waiting' }).toBe('OK 0');
  return last!;
}

function logOf(server: OwnServer): string {
  return readFileSync(server.logFile, 'utf8');
}

/** The classes of `org.postgresql` the server's JVM has loaded (jcmd, the JDK's own). */
function postgresClassesLoaded(server: OwnServer): number {
  const out = execFileSync('jcmd', [String(server.pid), 'VM.class_hierarchy'], { encoding: 'utf8', maxBuffer: 256 * 1024 * 1024, timeout: 60_000 });
  return out.split(/\r?\n/).filter((line) => line.includes('org.postgresql.')).length;
}

/** An update that moves object `entityId` (made as createSymbol's `index`) to a place of `step`: latitude ≠ longitude. */
function moved(layerId: string, entityId: string, index: number, step: number) {
  const r = createSymbol(layerId, index, { name: `ITA ${index}` });
  return { ...r, operation: 'update', entityId, data: { ...r.data, geometry: { type: 'Point', coordinates: [17.25 + step / 100, 62.4 + index / 1000] } } };
}

function deleted(entityId: string) {
  return { requestId: crypto.randomUUID(), entityType: 'object', operation: 'delete', entityId, source: { plugin: 'ita-test' } };
}

async function applied(client: LiveClient, request: unknown): Promise<{ sequenceNo: number }> {
  const outcome = await client.change(request);
  expect(outcome.outcome, JSON.stringify(outcome)).toBe('applied');
  changed(outcome.event.sequenceNo);
  return outcome.event;
}

async function created(client: LiveClient, layerId: string, count: number): Promise<Array<{ entityId: string; sequenceNo: number }>> {
  const events = await createSymbols(client, layerId, count);
  changed(events.at(-1).sequenceNo);
  return events;
}

/** Opens the Monitor in a page of its own and returns the Picture store tile. */
async function pictureTile(browser: Browser, server: OwnServer) {
  const page = await browser.newPage({ baseURL: server.baseUrl });
  await page.goto('/#monitor');
  return { page, tile: page.getByRole('group', { name: 'Picture store' }) };
}

test('a restart keeps the picture (a clean stop and a hard kill); the copy in at the first start against an empty schema leaves the file store as it was; the copy back fills an empty file store (ADR-0068 points 5 and 8, C2, C3)', async ({}, testInfo) => {
  const schema = newSchema();
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      try {
        // The file store first: a layer of the test's own, 30 symbols, one renamed and one deleted.
        let server = await start();
        let client = await LiveClient.open(server.baseUrl);
        await client.subscribe();
        const layer = createLayer('ITA PostgreSQL');
        await applied(client, layer);
        const made = await created(client, layer.entityId, 30);
        await applied(client, { ...createSymbol(layer.entityId, 3, { name: 'ITA renamed' }), operation: 'update', entityId: made[3].entityId });
        await applied(client, deleted(made[7].entityId));
        await client.close();
        const inFiles = pictureOf(await snapshotOf(server));
        expect((await picture(server)).store, 'the default store').toBe('files');
        await stopOwnServer(server);
        const snapshotFile = join(folders.dataDir, 'snapshot.json');
        const journalFile = join(folders.dataDir, 'journal.jsonl');
        const filesBefore = [snapshotFile, journalFile].map((f) => (existsSync(f) ? readFileSync(f, 'utf8') : null));

        // The first start against the empty schema copies the picture in.
        const args = pictureArgs(folders.dataDir, { schema });
        server = await start(args);
        expect(logOf(server), 'the copy in, in the log').toMatch(new RegExp(`Copied the picture into .*: ${inFiles.layers.length} layers and ${inFiles.objects.length} objects, in \\d+ ms; the file store in .* is left as it was`));
        // The copy in writes one create event per layer and object after the file store's sequence number (README,
        // "The copies"), so the sequence goes on from there; the layers and objects are the same, each whole.
        const copiedIn = pictureOf(await snapshotOf(server));
        testInfo.annotations.push({ type: 'the sequence number', description: `${inFiles.sequenceNo} in the file store, ${copiedIn.sequenceNo} after the copy in of ${inFiles.layers.length} layers and ${inFiles.objects.length} objects` });
        expect({ ...copiedIn, sequenceNo: 0 }, 'the picture after the copy in').toEqual({ ...inFiles, sequenceNo: 0 });
        expect(copiedIn.sequenceNo, 'the sequence goes on after the file store\'s').toBeGreaterThanOrEqual(inFiles.sequenceNo);
        expect(storedSequence(schema), 'the database\'s sequence').toBe(copiedIn.sequenceNo);
        const health = await picture(server);
        testInfo.annotations.push({ type: 'the Monitor after the copy in', description: JSON.stringify(health) });
        expect(health, 'the Monitor\'s core.picture').toMatchObject({ store: 'postgresql', state: 'OK', backlog: 0, maxBacklog: 100_000, maxAwaySeconds: 300 });
        expect([snapshotFile, journalFile].map((f) => (existsSync(f) ? readFileSync(f, 'utf8') : null)), 'the file store left as it was').toEqual(filesBefore);
        expect(sql(`SELECT count(*) FROM ${schema}.objects`), 'the objects in the database').toEqual([[String(inFiles.objects.length)]]);
        expect(Number(sql(`SELECT count(*) FROM ${schema}.layers`)[0][0]), 'the layers in the database').toBe(inFiles.layers.length);
        expect(postgresClassesLoaded(server), 'the JDBC driver loaded with the PostgreSQL store').toBeGreaterThan(0);

        // Changes, written; then a hard kill.
        client = await LiveClient.open(server.baseUrl);
        await client.subscribe();
        for (let i = 10; i < 15; i++) await applied(client, moved(layer.entityId, made[i].entityId, i, 1));
        const more = await created(client, layer.entityId, 3);
        await applied(client, deleted(made[20].entityId));
        await client.close();
        const beforeKill = pictureOf(await snapshotOf(server));
        expect(beforeKill.objects.map((o) => o.id), 'the new objects').toEqual(expect.arrayContaining(more.map((e) => e.entityId)));
        await written(server, schema);
        await server.kill();

        server = await start(args);
        expect(logOf(server), 'no second copy in').not.toMatch(/Copied the picture into/);
        expect(logOf(server), 'read from the database').toMatch(new RegExp(`Read the picture from .*: ${beforeKill.layers.length} layers and ${beforeKill.objects.length} objects at sequence ${beforeKill.sequenceNo}`));
        expect(pictureOf(await snapshotOf(server)), 'the picture after a hard kill').toEqual(beforeKill);

        // One more change, a clean stop and a start.
        client = await LiveClient.open(server.baseUrl);
        await client.subscribe();
        const last = await applied(client, moved(layer.entityId, made[11].entityId, 11, 2));
        expect(last.sequenceNo, 'the sequence goes on').toBe(beforeKill.sequenceNo + 1);
        await client.close();
        const beforeStop = pictureOf(await snapshotOf(server));
        await stopOwnServer(server);
        server = await start(args);
        const afterStop = pictureOf(await snapshotOf(server));
        expect(afterStop, 'the picture after a clean stop').toEqual(beforeStop);
        await stopOwnServer(server);
        expect([snapshotFile, journalFile].map((f) => (existsSync(f) ? readFileSync(f, 'utf8') : null)), 'the file store still as it was').toEqual(filesBefore);

        // The copy back, into an empty file store of another server.
        await withOwnServers(testInfo, async (back, startBack) => {
          try {
            const backServer = await startBack(pictureArgs(back.dataDir, { schema, store: 'files', copyBack: true }));
            expect(logOf(backServer), 'the copy back, in the log').toMatch(new RegExp(`Copied the picture back from .* into the file store in .*: ${afterStop.layers.length} layers and ${afterStop.objects.length} objects, in \\d+ ms; the database is left as it was`));
            expect(pictureOf(await snapshotOf(backServer)), 'the picture after the copy back').toEqual(afterStop);
            expect((await picture(backServer)).store, 'the file store').toBe('files');
            expect(existsSync(join(back.dataDir, 'snapshot.json')), 'the copy back\'s snapshot.json').toBe(true);
            expect(sql(`SELECT count(*) FROM ${schema}.objects`), 'the database left as it was').toEqual([[String(afterStop.objects.length)]]);
            await stopOwnServer(backServer);
          } finally {
            removePictureCredentials(back.dataDir);
          }
        });
      } finally {
        removePictureCredentials(folders.dataDir);
      }
    });
  } finally {
    dropSchema(schema);
  }
});

test('the database away and back: changes go on in memory with the store DEGRADED, past max-away UNAVAILABLE and saved changes refused with STORE_UNAVAILABLE; once it is back everything waiting is written and nothing is lost (ADR-0068 point 9, C4)', async ({ browser }, testInfo) => {
  const schema = newSchema();
  const relay = await startRelay(E1!.host, E1!.port);
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      try {
        const args = pictureArgs(folders.dataDir, { schema, port: relay.port, limits: { maxAway: '20s' } });
        let server = await start(args);
        const client = await LiveClient.open(server.baseUrl);
        await client.subscribe();
        const layer = createLayer('ITA away');
        await applied(client, layer);
        const made = await created(client, layer.entityId, 20);
        await written(server, schema);
        expect(await picture(server), 'the limits on the Monitor').toMatchObject({ maxBacklog: 100_000, maxAwaySeconds: 20 });
        const { page, tile } = await pictureTile(browser, server);
        await expect(tile, 'the tile while the database is there').toContainText('PostgreSQL');

        // Away: the changes are applied and wait in memory.
        await relay.cut();
        const cutAt = Date.now();
        for (let i = 0; i < 10; i++) await applied(client, moved(layer.entityId, made[i].entityId, i, 3));
        let degraded: Picture | undefined;
        await expect.poll(async () => (degraded = await picture(server)).state, { timeout: 15_000, message: 'DEGRADED while writes fail' }).toBe('DEGRADED');
        testInfo.annotations.push({ type: 'degraded', description: JSON.stringify(degraded) });
        expect(degraded!.backlog, 'the changes wait').toBeGreaterThanOrEqual(10);
        expect(degraded!.awaySinceMillis, 'away since').not.toBeNull();
        expect(degraded!.lastError, 'why').toBeTruthy();
        await expect(tile, 'the tile while degraded').toContainText('Degraded');
        await expect(tile, 'the tile\'s chip').toContainText('changes wait in memory');

        // Past max-away: refused.
        let unavailable: Picture | undefined;
        await expect.poll(async () => (unavailable = await picture(server)).state, { timeout: 40_000, intervals: [1_000], message: 'UNAVAILABLE past max-away' }).toBe('UNAVAILABLE');
        const awayFor = Date.now() - cutAt;
        testInfo.annotations.push({ type: 'unavailable', description: `after ${awayFor} ms: ${JSON.stringify(unavailable)}` });
        expect(awayFor, 'not before max-away').toBeGreaterThanOrEqual(19_000);
        const refusedRequest = createSymbol(layer.entityId, 500, { name: 'ITA refused' });
        const refused = await client.change(refusedRequest);
        testInfo.annotations.push({ type: 'refused', description: JSON.stringify(refused) });
        expect(refused.outcome, 'a create refused').toBe('rejected');
        expect(refused.rejection.code).toBe('STORE_UNAVAILABLE');
        expect(refused.rejection.message).toBe('the picture cannot be saved now: its database is away; try again later');
        const refusedMove = await client.change(moved(layer.entityId, made[0].entityId, 0, 4));
        expect(refusedMove.rejection?.code, 'an update refused').toBe('STORE_UNAVAILABLE');
        await expect(tile, 'the tile while unavailable').toContainText('Unavailable');
        await expect(tile, 'the tile\'s chip').toContainText('saved changes refused');

        // Back: written, taken again.
        await relay.restore();
        await expect.poll(async () => (await picture(server)).state, { timeout: 30_000, message: 'OK once it is back' }).toBe('OK');
        const back = await written(server, schema);
        testInfo.annotations.push({ type: 'back', description: JSON.stringify(back) });
        await expect(tile, 'the tile once it is back').toContainText('PostgreSQL');
        await page.close();
        const after = await applied(client, createSymbol(layer.entityId, 600, { name: 'ITA after' }));
        await client.close();
        const beforeStop = pictureOf(await snapshotOf(server));
        expect(beforeStop.objects.map((o) => o.id), 'the refused create is not there').not.toContain(refusedRequest.entityId);
        await written(server, schema);
        await stopOwnServer(server, {
          expectedLog: [
            /The picture's database .* could not be written .*; \d+ changes wait, trying again/,
            /The picture's store is unavailable: \d+ changes wait.*; saved changes are refused \(STORE_UNAVAILABLE\) until it is written again/,
          ],
        });
        expect(logOf(server), 'written again').toMatch(/The picture's database is written again after \d+ failed tries; \d+ changes were waiting/);
        expect(logOf(server), 'taken again').toMatch(/The picture's store is written again: saved changes are taken again/);

        // Nothing lost: the moves made while away, and the create after, after a restart.
        server = await start(args);
        const restarted = pictureOf(await snapshotOf(server));
        expect(restarted, 'the picture after a restart').toEqual(beforeStop);
        expect(restarted.sequenceNo).toBe(after.sequenceNo);
        const firstMoved = restarted.objects.find((o) => o.id === made[0].entityId) as { geometry: { coordinates: number[] } };
        expect(firstMoved.geometry.coordinates[0], 'a move made while away (longitude)').toBeCloseTo(17.28, 9);
        expect(firstMoved.geometry.coordinates[1], 'a move made while away (latitude)').toBeCloseTo(62.4, 9);
        await stopOwnServer(server);
      } finally {
        removePictureCredentials(folders.dataDir);
      }
    });
  } finally {
    await relay.close();
    dropSchema(schema);
  }
});

test('STORE_UNAVAILABLE past max-backlog: with the database away, saved changes are refused once more than max-backlog wait, and taken again when it is back (ADR-0068 point 9, C4)', async ({}, testInfo) => {
  const schema = newSchema();
  const relay = await startRelay(E1!.host, E1!.port);
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      try {
        const server = await start(pictureArgs(folders.dataDir, { schema, port: relay.port, limits: { maxBacklog: 25 } }));
        const client = await LiveClient.open(server.baseUrl);
        await client.subscribe();
        const layer = createLayer('ITA backlog');
        await applied(client, layer);
        await created(client, layer.entityId, 5);
        await written(server, schema);
        await relay.cut();
        // One change at a time until one is refused: about 25 wait first.
        let accepted = 0;
        let refused: { outcome: string; rejection: { code: string } } | null = null;
        for (let i = 0; i < 100 && refused === null; i++) {
          const outcome = await client.change(createSymbol(layer.entityId, 100 + i));
          if (outcome.outcome === 'applied') {
            accepted++;
            changed(outcome.event.sequenceNo);
          }
          else refused = outcome;
          await new Promise((resolve) => setTimeout(resolve, 100));
        }
        const health = await picture(server);
        testInfo.annotations.push({ type: 'refused', description: `after ${accepted} accepted: ${JSON.stringify(refused)}; ${JSON.stringify(health)}` });
        expect(refused, 'a change refused').not.toBeNull();
        expect(refused!.rejection.code).toBe('STORE_UNAVAILABLE');
        expect(accepted, 'refused past 25 waiting, not before').toBeGreaterThanOrEqual(25);
        expect(health).toMatchObject({ state: 'UNAVAILABLE', maxBacklog: 25 });
        expect(health.backlog, 'the backlog past its limit').toBeGreaterThanOrEqual(25);
        await relay.restore();
        await written(server, schema);
        await applied(client, createSymbol(layer.entityId, 900));
        await client.close();
        await written(server, schema);
        expect(Number(sql(`SELECT count(*) FROM ${schema}.objects`)[0][0]), 'every accepted create in the database').toBe(5 + accepted + 1);
        await stopOwnServer(server, {
          expectedLog: [
            /The picture's database .* could not be written .*; \d+ changes wait, trying again/,
            /The picture's store is unavailable: \d+ changes wait.*; saved changes are refused \(STORE_UNAVAILABLE\)/,
          ],
        });
      } finally {
        removePictureCredentials(folders.dataDir);
      }
    });
  } finally {
    await relay.close();
    dropSchema(schema);
  }
});

test('a start with PostgreSQL chosen is refused while the database cannot be reached, and says why (ADR-0068 point 3)', async ({}, testInfo) => {
  const schema = newSchema();
  const relay = await startRelay(E1!.host, E1!.port);
  const port = relay.port;
  await relay.cut();
  await withOwnServers(testInfo, async (folders, start) => {
    try {
      const error = await start(pictureArgs(folders.dataDir, { schema, port })).then(() => null, (e: Error) => e);
      expect(error?.message, 'the start refused').toMatch(/the server exited during start-up/);
      const log = readFileSync(testInfo.outputPath('server-1.log'), 'utf8');
      testInfo.annotations.push({ type: 'why', description: log.split(/\r?\n/).filter((l) => l.includes('picture\'s database')).slice(0, 3).join(' | ') });
      expect(log, 'the reason, naming the database').toMatch(new RegExp(`The picture's database ${E1!.user}@${E1!.host.replace(/\./g, '\\.')}:${port}/${E1!.database} \\(schema ${schema}\\) cannot be read`));
      expect(log, 'no password in the log').not.toContain(postgresCredentials().password);
    } finally {
      removePictureCredentials(folders.dataDir);
    }
  });
  expect(sql(`SELECT count(*) FROM information_schema.schemata WHERE schema_name = '${schema}'`), 'nothing made in the database').toEqual([['0']]);
});

test('a run with no database at all: the file store, OK on the Monitor, and no JDBC driver loaded (ADR-0068 points 2 and 3, C2)', async ({ browser }, testInfo) => {
  await withOwnServers(testInfo, async (folders, start) => {
    const server = await start();
    const client = await LiveClient.open(server.baseUrl);
    await client.subscribe();
    const layer = createLayer('ITA files');
    await applied(client, layer);
    await created(client, layer.entityId, 5);
    await client.close();
    expect(await picture(server), 'the Monitor\'s core.picture').toMatchObject({ store: 'files', state: 'OK', backlog: 0 });
    const { page, tile } = await pictureTile(browser, server);
    await expect(tile, 'the tile').toContainText('Files');
    await expect(tile, 'the tile\'s note').toContainText('snapshot and journal in the data folder');
    await page.close();
    expect(postgresClassesLoaded(server), 'no org.postgresql class loaded').toBe(0);
    expect(logOf(server), 'nothing about a database').not.toMatch(/picture's database|PostgreSQL|jdbc/i);
    await stopOwnServer(server);
    expect(existsSync(join(folders.dataDir, 'journal.jsonl')) || existsSync(join(folders.dataDir, 'snapshot.json')), 'the picture in the data folder').toBe(true);
  });
});
