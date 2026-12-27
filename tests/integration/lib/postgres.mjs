// The PostgreSQL picture store's helpers (M11 T1; ADR-0068, the CDA's C2 to C4) against the ESA's E1
// (external/postgres/README.md): its credentials file, read here and never printed; the server's
// settings for it, the password only in the test's own settings/credentials/postgresql.properties; a
// relay of the test's own between the server and the database, cut and restored to make the database
// go away and come back while E1 itself keeps running (the ITA never stops a service it did not start);
// and SQL through lib/PgQuery.java with the JDBC driver from the server jar (nothing installed).
// Each test uses a schema of its own (emc2.picture.postgresql.schema, made by ECore) and drops it.
// Plain Node.js.
import { execFileSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { createConnection, createServer } from 'node:net';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { externalPath } from './external.mjs';
import { emccFolderOf, jarPath, runFoldersParent } from './server.mjs';

/** The ESA's credentials file for E1 ('' without EMC2_EXTERNAL_ROOT). */
export const postgresCredentialsFile = externalPath('credentials', 'postgres', 'postgres.json');

/** E1's host, port, database, user and password. Never print it. */
export function postgresCredentials() {
  const c = JSON.parse(readFileSync(postgresCredentialsFile, 'utf8'));
  return { host: c.host, port: Number(c.port), database: c.database, user: c.user, password: c.password };
}

/** Whether something answers on host:port within 3 s (E1 running; its own status.mjs is the ESA's). */
export function reachable(host, port) {
  return new Promise((resolve) => {
    const socket = createConnection({ host, port });
    const done = (ok) => {
      socket.destroy();
      resolve(ok);
    };
    socket.setTimeout(3_000, () => done(false));
    socket.once('connect', () => done(true));
    socket.once('error', () => done(false));
  });
}

/** A schema name of the test's own: ita_ and 12 hex digits (plain, so ECore's checks and SQL take it as it is). */
export function newSchema() {
  return `ita_${randomBytes(6).toString('hex')}`;
}

function propertiesValue(value) {
  return value.replace(/\\/g, '\\\\').replace(/([:=#!])/g, '\\$1').replace(/^ /, '\\ ');
}

/**
 * The server arguments for the picture in E1's `schema`, reached at `port` (a relay's, or E1's own),
 * and the password written into the test server's settings/credentials/postgresql.properties
 * (its emcc folder beside `dataDir`). `store` is postgresql, or files with `copyBack`. `limits`:
 * maxBacklog, maxAway (e.g. '20s'). Remove the file with `removePictureCredentials` when done.
 */
export function pictureArgs(dataDir, { schema, port, store = 'postgresql', copyBack = false, limits = {} }) {
  const c = postgresCredentials();
  const credentials = join(emccFolderOf(dataDir), 'settings', 'credentials');
  mkdirSync(credentials, { recursive: true });
  writeFileSync(join(credentials, 'postgresql.properties'), `emc2.picture.postgresql.password=${propertiesValue(c.password)}\n`);
  return [
    `--emc2.picture.store=${store}`,
    `--emc2.picture.postgresql.host=${c.host}`,
    `--emc2.picture.postgresql.port=${port ?? c.port}`,
    `--emc2.picture.postgresql.database=${c.database}`,
    `--emc2.picture.postgresql.user=${c.user}`,
    `--emc2.picture.postgresql.schema=${schema}`,
    ...(copyBack ? ['--emc2.picture.copy-back=true'] : []),
    ...(limits.maxBacklog !== undefined ? [`--emc2.picture.postgresql.max-backlog=${limits.maxBacklog}`] : []),
    ...(limits.maxAway !== undefined ? [`--emc2.picture.postgresql.max-away=${limits.maxAway}`] : []),
  ];
}

/** Removes the password file `pictureArgs` wrote (also when the test failed and its folders are kept). */
export function removePictureCredentials(dataDir) {
  rmSync(join(emccFolderOf(dataDir), 'settings', 'credentials', 'postgresql.properties'), { force: true });
}

/**
 * A TCP relay on 127.0.0.1 to host:port. `cut()` closes the listener and every open connection, as a
 * database that stopped would (connections reset, new ones refused); `restore()` listens again on the
 * same port. `connections` counts those accepted.
 */
export async function startRelay(host, port) {
  const sockets = new Set();
  let connections = 0;
  let listener = null;
  let relayPort = 0;
  const listen = () =>
    new Promise((resolve, reject) => {
      const server = createServer((inbound) => {
        connections++;
        const outbound = createConnection({ host, port });
        sockets.add(inbound);
        sockets.add(outbound);
        const end = () => {
          inbound.destroy();
          outbound.destroy();
          sockets.delete(inbound);
          sockets.delete(outbound);
        };
        inbound.on('error', end).on('close', end);
        outbound.on('error', end).on('close', end);
        inbound.pipe(outbound);
        outbound.pipe(inbound);
      });
      server.once('error', reject);
      server.listen(relayPort, '127.0.0.1', () => {
        relayPort = server.address().port;
        listener = server;
        resolve();
      });
    });
  await listen();
  const cut = async () => {
    const server = listener;
    listener = null;
    for (const s of sockets) s.destroy();
    sockets.clear();
    if (server) await new Promise((resolve) => server.close(() => resolve()));
  };
  return {
    get port() {
      return relayPort;
    },
    get connections() {
      return connections;
    },
    cut,
    restore: async () => {
      if (listener === null) await listen();
    },
    close: cut,
  };
}

const helper = join(dirname(fileURLToPath(import.meta.url)), 'PgQuery.java');
let driverJar = null;

/** The JDBC driver's jar, extracted from the server jar of this build (once per build). */
function driverPath() {
  if (driverJar !== null) return driverJar;
  if (!existsSync(jarPath)) throw new Error(`no server jar at ${jarPath} (build first)`);
  const folder = join(dirname(runFoldersParent()), `pgjdbc-${Math.round(statSync(jarPath).mtimeMs)}`);
  const libs = join(folder, 'BOOT-INF', 'lib');
  const found = () => (existsSync(libs) ? readdirSync(libs).filter((n) => /^postgresql-.*\.jar$/.test(n)) : []);
  if (found().length === 0) {
    mkdirSync(folder, { recursive: true });
    const names = execFileSync('jar', ['tf', jarPath], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 })
      .split(/\r?\n/)
      .filter((n) => /^BOOT-INF\/lib\/postgresql-[^/]*\.jar$/.test(n));
    if (names.length !== 1) throw new Error(`the server jar should hold one JDBC driver, found: ${names.join(', ')}`);
    execFileSync('jar', ['xf', jarPath, ...names], { cwd: folder, timeout: 60_000 });
  }
  driverJar = join(libs, found()[0]);
  return driverJar;
}

/** Runs one SQL statement against E1 as its role; returns the rows, each an array of strings (null as 'null'). */
export function sql(statement) {
  const c = postgresCredentials();
  const url = `jdbc:postgresql://${c.host}:${c.port}/${c.database}`;
  const output = execFileSync('java', ['--class-path', driverPath(), helper, url, c.user, statement], {
    encoding: 'utf8',
    timeout: 60_000,
    env: { ...process.env, EMC2_ITA_PG_PASSWORD: c.password },
  });
  return output.split(/\r?\n/).filter((line) => line !== '').map((line) => line.split('\t'));
}

/** `YYYY-MM-DD`, the UTC day of `ms` (milliseconds since 1970). */
export function utcDay(ms) {
  return new Date(ms).toISOString().slice(0, 10);
}

/** The table of the event table's partition for a UTC day `YYYY-MM-DD`, with its schema. */
export function dayPartition(schema, day) {
  return `${schema}.events_${day.replace(/-/g, '')}`;
}

/**
 * Makes a UTC day's partition of `schema`'s event table as the store does from M12 (PostgresPictureStore.dayPartitionSql:
 * its bounds as UTC instants), if it is missing. For days made old (M12 T2).
 */
export function makeDayPartition(schema, day) {
  const next = utcDay(Date.parse(`${day}T00:00:00Z`) + 86_400_000);
  sql(`create table if not exists ${dayPartition(schema, day)} partition of ${schema}.events for values from ('${day}T00:00:00Z') to ('${next}T00:00:00Z')`);
}

/** Drops a schema of the test's own (newSchema's names only) with everything in it. */
export function dropSchema(schema) {
  if (!/^ita_[0-9a-f]{12}$/.test(schema)) throw new Error(`not a test schema: ${schema}`);
  sql(`DROP SCHEMA IF EXISTS ${schema} CASCADE`);
}

/**
 * The schema of a run with `run.mjs --picture-store postgresql` (T2) for a server's data folder: ita_pg_
 * and 12 hex digits of the folder's path, so a server started again on the same folder (a restart test)
 * finds its picture again, and two folders never share one.
 */
export function storeSchemaOf(dataDir) {
  return `ita_pg_${createHash('sha256').update(resolve(dataDir)).digest('hex').slice(0, 12)}`;
}

/** Drops every schema `storeSchemaOf` names (ita_pg_ only); gives how many there were. */
export function dropRunSchemas() {
  const names = sql("SELECT nspname FROM pg_namespace WHERE nspname ~ '^ita_pg_[0-9a-f]{12}$'").map((r) => r[0]);
  for (const name of names) sql(`DROP SCHEMA IF EXISTS ${name} CASCADE`);
  return names.length;
}
