// The upgrade from the previous release (M12 T6; ADR-0076, docs/architecture/upgrade.md; server/README.md "The upgrade
// tool"; the release's readme "Upgrading from the previous release"): an old release folder set up as an admin sets one
// up, the new release's upgrade.bat or upgrade.sh run against it, and the two folders compared.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { appendFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { join, relative, sep } from 'node:path';
import { expect, test } from '@playwright/test';
import { closedOf, isWindows, killTree, spawnGroup } from './processes.mjs';

/** The release zips: the new one (tested) and the old one it upgrades from. */
export const NEW_ZIP = process.env.EMC2_RELEASE_ZIP ?? '';
export const OLD_ZIP = process.env.EMC2_RELEASE_ZIP_BEFORE ?? '';
export const ZIPS_MISSING =
  NEW_ZIP === '' || OLD_ZIP === ''
    ? 'set EMC2_RELEASE_ZIP to the new release zip and EMC2_RELEASE_ZIP_BEFORE to the previous release\'s zip (M12: the M11 release)'
    : undefined;

const UPGRADE_MS = 300_000;

export function versionOf(folder: string): string {
  return /emcc\.version=(.*)/.exec(readFileSync(join(folder, 'version.properties'), 'utf8'))![1].trim();
}

/** Every file below `folder` (relative path with '/', SHA-256 of its bytes), sorted; `skip` leaves out paths. */
export function tree(folder: string, skip: (path: string) => boolean = () => false): Record<string, string> {
  const out: Record<string, string> = {};
  if (!existsSync(folder)) return out;
  for (const entry of readdirSync(folder, { withFileTypes: true, recursive: true })) {
    if (!entry.isFile()) continue;
    const path = relative(folder, join(entry.parentPath, entry.name)).split(sep).join('/');
    if (skip(path)) continue;
    out[path] = createHash('sha256').update(readFileSync(join(entry.parentPath, entry.name))).digest('hex');
  }
  return Object.fromEntries(Object.entries(out).sort(([a], [b]) => a.localeCompare(b)));
}

/** The paths that differ between two trees: added, removed, changed. */
export function treeChanges(before: Record<string, string>, after: Record<string, string>): { added: string[]; removed: string[]; changed: string[] } {
  return {
    added: Object.keys(after).filter((p) => !(p in before)),
    removed: Object.keys(before).filter((p) => !(p in after)),
    changed: Object.keys(after).filter((p) => p in before && before[p] !== after[p]),
  };
}

export type Upgrade = { code: number | null; output: string; report: string | null; reportFile: string | null };

/**
 * Runs the new folder's upgrade.bat (upgrade.sh) with `args` and the old folder; resolves with its exit code and output.
 * `typed` (Windows): the folder is written as an admin writes it in cmd or in PowerShell, in quotes and with a backslash at
 * its end if it has one (PowerShell passes a path without a space on unquoted); else Node quotes it, which doubles such a
 * backslash.
 */
export async function runUpgrade(newFolder: string, oldFolder: string, args: string[] = [], name = 'upgrade', typed?: 'cmd' | 'powershell'): Promise<Upgrade> {
  const before = new Set(existsSync(join(newFolder, 'logs')) ? readdirSync(join(newFolder, 'logs')) : []);
  const child = typed === 'cmd'
    ? spawnGroup('cmd.exe', [`/d /c .\\upgrade.bat ${[...args, `"${oldFolder}"`].join(' ')}`], { cwd: newFolder, stdio: ['ignore', 'pipe', 'pipe'], windowsVerbatimArguments: true })
    : typed === 'powershell'
    ? spawnGroup('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', `.\\upgrade.bat ${[...args, `'${oldFolder}'`].join(' ')}; exit $LASTEXITCODE`], { cwd: newFolder, stdio: ['ignore', 'pipe', 'pipe'] })
    : isWindows
    ? spawnGroup('cmd.exe', ['/d', '/c', '.\\upgrade.bat', ...args, oldFolder], { cwd: newFolder, stdio: ['ignore', 'pipe', 'pipe'] })
    : spawnGroup('./upgrade.sh', [...args, oldFolder], { cwd: newFolder, stdio: ['ignore', 'pipe', 'pipe'] });
  let output = '';
  child.stdout!.on('data', (c: Buffer) => (output += c.toString()));
  child.stderr!.on('data', (c: Buffer) => (output += c.toString()));
  const closed = closedOf(child);
  const timer = setTimeout(() => killTree(child.pid), UPGRADE_MS);
  await closed;
  clearTimeout(timer);
  const code = child.exitCode;
  writeFileSync(test.info().outputPath(`${name}-console.log`), output);
  const reports = existsSync(join(newFolder, 'logs')) ? readdirSync(join(newFolder, 'logs')).filter((f) => /^upgrade-.*\.log$/.test(f) && !before.has(f)) : [];
  const reportFile = reports.length > 0 ? join(newFolder, 'logs', reports.sort().at(-1)!) : null;
  const report = reportFile === null ? null : readFileSync(reportFile, 'utf8');
  test.info().annotations.push({ type: `${name}: exit ${code}`, description: output.trim().split(/\r?\n/).slice(-6).join(' | ') });
  return { code, output, report, reportFile };
}

/** A properties value, escaped. */
function propertiesValue(value: string): string {
  return value.replace(/\\/g, '\\\\').replace(/([:=#!])/g, '\\$1').replace(/^ /, '\\ ');
}

/** Appends the lines to the folder's settings/emcc.properties, under a comment, as an admin edits it. */
export function addSettings(folder: string, comment: string, lines: Record<string, string>): void {
  const text = [`\n# ${comment} (the ITA's T6)`, ...Object.entries(lines).map(([k, v]) => `${k}=${v}`), ''].join('\n');
  appendFileSync(join(folder, 'settings', 'emcc.properties'), text);
}

/** Writes a credentials file `name` with the one key and value (the file the release ships with that key commented). */
export function writeCredential(folder: string, name: string, key: string, value: string): void {
  const dir = join(folder, 'settings', 'credentials');
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, name), `# Written by the ITA's T6 test.\n${key}=${propertiesValue(value)}\n`);
}

/** The secret-holding files the test wrote, removed from a kept folder (a failed test keeps its folders). */
export function removeSecrets(folder: string): void {
  const dir = join(folder, 'settings', 'credentials');
  if (!existsSync(dir)) return;
  for (const name of readdirSync(dir)) {
    if (/-example\.properties$/.test(name)) continue;
    rmSync(join(dir, name), { force: true });
  }
}

/**
 * Narrows the folder's settings/credentials/ as service-install.bat does for the service account (ADR-0060): no
 * inherited entries, full control for this account only. Windows only; on Linux the files are made 0600.
 */
export function narrowCredentials(folder: string): void {
  const dir = join(folder, 'settings', 'credentials');
  if (!isWindows) {
    for (const name of readdirSync(dir)) execFileSync('chmod', ['600', join(dir, name)]);
    execFileSync('chmod', ['700', dir]);
    return;
  }
  const user = `${process.env.USERDOMAIN ?? ''}\\${process.env.USERNAME ?? ''}`.replace(/^\\/, '');
  execFileSync('icacls', [dir, '/inheritance:r', '/grant:r', `${user}:(OI)(CI)F`], { encoding: 'utf8' });
}

/** The folder's and each file's access list in settings/credentials/, with the folder's path taken out, sorted. */
export function credentialsAcl(folder: string): string[] {
  const dir = join(folder, 'settings', 'credentials');
  if (!isWindows) {
    return [dir, ...readdirSync(dir).map((n) => join(dir, n))].map((p) => `${relative(folder, p)} ${(statSync(p).mode & 0o777).toString(8)}`).sort();
  }
  const out: string[] = [];
  for (const path of [dir, ...readdirSync(dir).map((n) => join(dir, n))]) {
    const text = execFileSync('icacls', [path], { encoding: 'utf8' });
    const lines = text.split(/\r?\n/).filter((l) => l.trim() !== '' && !/^Successfully processed/.test(l));
    const name = relative(folder, path).split(sep).join('/');
    for (const [i, line] of lines.entries()) out.push(`${name}: ${(i === 0 ? line.slice(path.length) : line).trim()}`);
  }
  return out.sort();
}

/** True when `small` is contained in `big`: every key of an object, every element of an array at its place, equal leaves. */
export function containedIn(small: unknown, big: unknown): boolean {
  if (Array.isArray(small)) return Array.isArray(big) && small.length === big.length && small.every((v, i) => containedIn(v, big[i]));
  if (small !== null && typeof small === 'object') {
    return big !== null && typeof big === 'object' && !Array.isArray(big) && Object.entries(small).every(([k, v]) => containedIn(v, (big as Record<string, unknown>)[k]));
  }
  return small === big;
}

type Schema = { type?: string | string[]; enum?: unknown[]; minimum?: number; maximum?: number; pattern?: string; properties?: Record<string, Schema>; readOnly?: boolean };

/**
 * A plugin's values with every top-level scalar it can change set to another valid value: a boolean turned, a number
 * moved within its bounds, another choice of an enum, another colour for a #rrggbb pattern. Other strings, objects and
 * arrays stay as they are (lists are set by `LINKS`). Returns the values and the keys changed.
 */
export function changedValues(schema: Schema, values: Record<string, unknown>): { values: Record<string, unknown>; keys: string[] } {
  const out: Record<string, unknown> = { ...values };
  const keys: string[] = [];
  for (const [key, s] of Object.entries(schema.properties ?? {})) {
    if (s.readOnly) continue;
    const v = values[key];
    const type = Array.isArray(s.type) ? s.type[0] : s.type;
    let next: unknown;
    if (s.enum !== undefined) next = s.enum.find((e) => e !== v);
    else if (type === 'boolean' && typeof v === 'boolean') next = !v;
    else if ((type === 'integer' || type === 'number') && typeof v === 'number') {
      const step = type === 'integer' ? 1 : (s.maximum ?? 2) - (s.minimum ?? 0) <= 1 ? 0.05 : 1;
      const up = Math.round((v + step) * 1000) / 1000;
      const down = Math.round((v - step) * 1000) / 1000;
      next = s.maximum === undefined || up <= s.maximum ? up : s.minimum === undefined || down >= s.minimum ? down : undefined;
    } else if (type === 'string' && typeof v === 'string' && s.pattern !== undefined && /#\[0-9a-f/i.test(s.pattern) && /^#[0-9a-f]{6}$/i.test(v)) {
      next = v.toLowerCase() === '#123456' ? '#654321' : '#123456';
    }
    if (next === undefined) continue;
    out[key] = next;
    keys.push(key);
  }
  return { values: out, keys };
}

/**
 * Lists for the plugins whose settings are lists only, each entry off, so that nothing is opened: an ingest link
 * each for adsb, ais and mavlink, a WMS server for basemap-wms, on ports nothing listens on; fmv's WMS cache size.
 */
export const LISTS: Record<string, Record<string, unknown>> = {
  adsb: { links: [{ name: 'ita-t6', host: '127.0.0.1', port: 30993, enabled: false }] },
  ais: { links: [{ name: 'ita-t6', mode: 'tcp-client', host: '127.0.0.1', port: 30994, enabled: false }] },
  mavlink: { links: [{ name: 'ita-t6', listen: { address: '127.0.0.1', port: 30995 }, enabled: false }] },
  'basemap-wms': { servers: [{ id: 'ita-t6', name: 'ITA T6', url: 'http://127.0.0.1:30996/ows' }] },
  // fmv's own values are folders, a link list and its WMS object: the WMS cache, with the WMS off as by default.
  fmv: { wms: { enabled: false, cacheMegabytes: 300 } },
};
