// Tests for tools/bat-click.mjs: the release's .bat scripts wait for a key only when double-clicked (UX-1, UX-2).
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import test from 'node:test';
import { folderArgument, pauseWhenClicked } from './bat-click.mjs';

const windows = process.platform === 'win32';
const script = (code, opts) =>
  pauseWhenClicked(['@echo off', 'rem a test', 'setlocal', 'if "%~1"=="" (echo no argument& exit /b 3)', `echo arg %~1& exit /b ${code}`, ''], opts).join('\r\n');

/** Runs the script as Explorer does (cmd /c ""<path>" "), or as a harness does (cmd /d /c .\x.bat), with no keyboard. */
function run(dir, name, { clicked, args = [] }) {
  const line = clicked ? `/c ""${join(dir, name)}" ${args.join(' ')}"` : `/d /c .\\${name} ${args.join(' ')}`;
  const r = spawnSync('cmd.exe', [line], { cwd: dir, stdio: ['ignore', 'pipe', 'pipe'], windowsVerbatimArguments: true, encoding: 'utf8' });
  return { code: r.status, out: r.stdout + r.stderr };
}

test('the body becomes :main between the header and the wait', () => {
  const lines = script(0).split('\r\n');
  assert.deepEqual(lines.slice(0, 3), ['@echo off', 'rem a test', 'setlocal']);
  assert.ok(lines.includes('if not "%RC%"=="0" call :clicked'));
  assert.ok(script(0, { always: true }).split('\r\n').includes('call :clicked'));
  assert.throws(() => pauseWhenClicked(['@echo off', ':main', '']), /own :main/);
});

test('double-clicked, a failure waits for a key; from a prompt or a harness it does not', { skip: !windows }, () => {
  const base = mkdtempSync(join(tmpdir(), 'emcc-click-'));
  try {
    // A folder name with a space, & and brackets, as an admin's may have.
    const dir = join(base, 'emcc M12 & (test)');
    mkdirSync(dir);
    writeFileSync(join(dir, 'fail.bat'), script(1));
    writeFileSync(join(dir, 'ok.bat'), script(0));
    writeFileSync(join(dir, 'always.bat'), script(0, { always: true }));
    const wait = /Press any key/;

    let r = run(dir, 'fail.bat', { clicked: true, args: ['x'] });
    assert.equal(r.code, 1);
    assert.match(r.out, /arg x/);
    assert.match(r.out, wait, 'Explorer, a failure');
    r = run(dir, 'fail.bat', { clicked: true });
    assert.equal(r.code, 3, 'an exit inside the body keeps its code');
    assert.match(r.out, wait);

    r = run(dir, 'fail.bat', { clicked: false, args: ['x'] });
    assert.equal(r.code, 1);
    assert.doesNotMatch(r.out, wait, 'a harness never waits');

    r = run(dir, 'ok.bat', { clicked: true, args: ['x'] });
    assert.equal(r.code, 0);
    assert.doesNotMatch(r.out, wait, 'success does not wait');

    r = run(dir, 'always.bat', { clicked: true, args: ['x'] });
    assert.equal(r.code, 0);
    assert.match(r.out, wait, 'the service scripts always wait when clicked');
    assert.doesNotMatch(run(dir, 'always.bat', { clicked: false, args: ['x'] }).out, wait);
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});

test('a folder with a backslash at its end reaches the program without a quote', { skip: !windows }, () => {
  const base = mkdtempSync(join(tmpdir(), 'emcc-folder-'));
  try {
    const old = join(base, 'emcc M11 & (old)');
    mkdirSync(old);
    // As upgrade.bat hands the folder on: a quoted argument of a program, here Node, which reads quotes as java does.
    writeFileSync(join(base, 'args.cjs'), 'console.log(JSON.stringify(process.argv.slice(2)));');
    writeFileSync(join(base, 'x.bat'), ['@echo off', 'setlocal', ...folderArgument('OLD'), `"${process.execPath}" args.cjs --check "%OLD%"`, ''].join('\r\n'));
    const passed = (arg) => {
      const r = spawnSync('cmd.exe', [`/d /c .\\x.bat ${arg}`], { cwd: base, stdio: ['ignore', 'pipe', 'pipe'], windowsVerbatimArguments: true, encoding: 'utf8' });
      const args = JSON.parse(r.stdout);
      assert.equal(args.length, 2, r.stdout);
      return resolve(args[1]);
    };
    assert.equal(passed('"emcc M11 & (old)"'), old);
    assert.equal(passed('"emcc M11 & (old)\\"'), old, 'as the Tab key writes it');
    assert.equal(passed(`"${old}\\"`), old);
    assert.equal(passed('C:\\'), 'C:\\', 'a drive\'s root stays the root');
  } finally {
    rmSync(base, { recursive: true, force: true });
  }
});
