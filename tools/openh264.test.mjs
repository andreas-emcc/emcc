// Tests for tools/openh264.mjs: install-openh264.sh asks for Cisco's licence, installs under the soname, refuses
// what is not a Linux library and leaves nothing behind. They use --file, so nothing is downloaded. They need sh and
// bzip2 (Linux; Git's on Windows) and are skipped without them.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { INSTALL_SCRIPT, OPENH264_FILE, OPENH264_SONAME, OPENH264_URL, OPENH264_VERSION, installScript } from './openh264.mjs';

const has = (cmd, args) => spawnSync(cmd, args, { stdio: 'ignore' }).status === 0;
const tools = has('sh', ['-c', 'command -v bunzip2 >/dev/null && command -v od >/dev/null']) && has('bzip2', ['--help']);
const skip = tools ? false : 'needs sh, bzip2, bunzip2 and od';
const ELF = Buffer.concat([Buffer.from([0x7f, 0x45, 0x4c, 0x46, 2, 1, 1]), Buffer.alloc(57, 7)]);

/** An unpacked release's shape: the script in the root, tools/ffmpeg/ beside it, and Cisco's file elsewhere. */
function release(content = ELF) {
  const base = mkdtempSync(join(tmpdir(), 'emcc-openh264-'));
  const dir = join(base, 'emcc M12 (test)');
  mkdirSync(join(dir, 'tools', 'ffmpeg'), { recursive: true });
  writeFileSync(join(dir, INSTALL_SCRIPT), installScript());
  const so = join(base, OPENH264_FILE.replace(/\.bz2$/, ''));
  writeFileSync(so, content);
  assert.equal(spawnSync('bzip2', ['-f', so]).status, 0);
  return { base, dir, file: join(base, OPENH264_FILE) };
}
function run(dir, args, input) {
  const r = spawnSync('sh', [INSTALL_SCRIPT, ...args], { cwd: dir, input: input ?? '', encoding: 'utf8' });
  return { code: r.status, out: r.stdout + r.stderr };
}
const leftovers = (dir) => readdirSync(join(dir, 'tools', 'ffmpeg')).filter((f) => f.startsWith('.openh264'));

test('the script names the pinned file, Cisco\'s address and the credit', () => {
  const s = installScript();
  assert.match(s, /^#!\/bin\/sh\n/);
  assert.ok(s.includes(`URL=${OPENH264_URL}`) && s.includes(`VERSION=${OPENH264_VERSION}`) && s.includes(`SONAME=${OPENH264_SONAME}`));
  assert.ok(s.includes('OpenH264 Video Codec provided by Cisco Systems, Inc.'));
  assert.ok(s.includes('--proto =https') && s.includes('--https-only'), 'downloads over https only');
  assert.equal(OPENH264_URL, 'https://ciscobinary.openh264.org/libopenh264-2.7.0-linux64.8.so.bz2');
  assert.ok(!/\r/.test(s), 'Unix line ends');
});

test('without the licence accepted it installs nothing', { skip }, () => {
  const { base, dir, file } = release();
  try {
    const r = run(dir, ['--file', file]);
    assert.equal(r.code, 1, r.out);
    assert.match(r.out, /Not installed: accept Cisco's licence/);
    assert.ok(!existsSync(join(dir, 'tools', 'ffmpeg', OPENH264_SONAME)));
    assert.deepEqual(leftovers(dir), []);
  } finally { rmSync(base, { recursive: true, force: true }); }
});

test('accepted, it installs Cisco\'s library under its soname and leaves no work folder', { skip }, () => {
  const { base, dir, file } = release();
  try {
    const r = run(dir, ['--accept-cisco-license', '--file', file]);
    assert.equal(r.code, 0, r.out);
    assert.match(r.out, /Installed: .*libopenh264\.so\.8\. Restart emcc/);
    assert.deepEqual(readFileSync(join(dir, 'tools', 'ffmpeg', OPENH264_SONAME)), ELF);
    assert.deepEqual(leftovers(dir), []);
    const again = run(dir, ['--accept-cisco-license', '--file', file]);
    assert.equal(again.code, 0, 'a second run replaces the file');
  } finally { rmSync(base, { recursive: true, force: true }); }
});

test('--dest installs elsewhere, e.g. on the build host', { skip }, () => {
  const { base, dir, file } = release();
  try {
    const dest = join(base, 'openh264');
    const r = run(dir, ['--accept-cisco-license', '--file', file, '--dest', dest]);
    assert.equal(r.code, 0, r.out);
    assert.ok(existsSync(join(dest, OPENH264_SONAME)));
  } finally { rmSync(base, { recursive: true, force: true }); }
});

test('it refuses what is not a Linux library, a missing file, a release without tools/ffmpeg and an unknown option', { skip }, () => {
  const { base, dir, file } = release(Buffer.from('<html>not found</html>'));
  try {
    const bad = run(dir, ['--accept-cisco-license', '--file', file]);
    assert.equal(bad.code, 1, bad.out);
    assert.match(bad.out, /not a Linux library/);
    assert.ok(!existsSync(join(dir, 'tools', 'ffmpeg', OPENH264_SONAME)));
    assert.deepEqual(leftovers(dir), []);
    assert.equal(run(dir, ['--accept-cisco-license', '--file', join(base, 'nothing.bz2')]).code, 1);
    assert.equal(run(dir, ['--frobnicate']).code, 2);
    rmSync(join(dir, 'tools'), { recursive: true });
    const r = run(dir, ['--accept-cisco-license', '--file', file]);
    assert.equal(r.code, 1);
    assert.match(r.out, /no tools\/ffmpeg folder/);
  } finally { rmSync(base, { recursive: true, force: true }); }
});
