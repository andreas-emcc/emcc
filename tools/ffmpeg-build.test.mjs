// Tests for tools/ffmpeg-build.mjs: the minimal LGPL ffmpeg of CR-0045.
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { assertLgpl21, checkOpenH264Headers, COMPONENTS, componentsFor, configureArgs, FFMPEG_VERSION, ffmpegName, ffmpegNotice, ffmpegSourceFiles, msysPath, OPENH264_HEADERS, openh264Pc, RPATH_ORIGIN, sha256, TARBALL, TARBALL_SHA256 } from './ffmpeg-build.mjs';

test('the release is pinned exactly, with a full SHA-256', () => {
  assert.match(FFMPEG_VERSION, /^\d+\.\d+\.\d+$/);
  assert.equal(TARBALL, `ffmpeg-${FFMPEG_VERSION}.tar.xz`);
  assert.match(TARBALL_SHA256, /^[0-9a-f]{64}$/);
});

test('the configure line disables everything and enables only the conversion\'s parts', () => {
  const args = configureArgs('/x');
  assert.equal(args.filter((a) => a === '--disable-everything').length, 1);
  assert.ok(args.indexOf('--disable-everything') < args.findIndex((a) => a.startsWith('--enable-decoder=')));
  assert.ok(args.includes('--disable-autodetect'));
  assert.ok(args.includes('--disable-network'));
  // One --enable-<kind>= per kind, naming all its parts (CR-0045 point 2, CR-0053).
  const enabled = (kind) => args.find((a) => a.startsWith(`--enable-${kind}=`))?.split('=')[1].split(',');
  assert.deepEqual(enabled('decoder'), ['mpeg2video', 'rawvideo']);
  assert.deepEqual(enabled('demuxer'), COMPONENTS.demuxer);
  assert.ok(COMPONENTS.demuxer.includes('rawvideo'));
  assert.ok(COMPONENTS.muxer.includes('h264'));
  assert.ok(COMPONENTS.bsf.includes('h264_metadata'));
  assert.deepEqual(enabled('encoder'), ['h264_mf']);
  assert.ok(enabled('protocol').includes('pipe'));
  assert.deepEqual(COMPONENTS.encoder, ['h264_mf'], 'one H.264 encoder, Windows\' own (owner VN A)');
  assert.ok(!COMPONENTS.protocol.some((p) => /http|tcp|udp|rtp|file/.test(p)), 'no network or file protocols');
});

test('the build stays LGPL-2.1-or-later', () => {
  assert.doesNotThrow(() => assertLgpl21(configureArgs('/x')));
  for (const bad of ['--enable-gpl', '--enable-nonfree', '--enable-version3']) {
    assert.throws(() => assertLgpl21([...configureArgs('/x'), bad]), /CR-0045/);
  }
});

test('Windows paths become MSYS2 paths', () => {
  assert.equal(msysPath('C:\\emcc-build'), '/c/emcc-build');
  assert.equal(msysPath('D:/x y/z'), '/d/x y/z');
});

test('sha256 hashes a file', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'emc2-ffmpeg-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(join(dir, 'a'), 'abc');
  assert.equal(sha256(join(dir, 'a')), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
});

test('the notice names the build, its source zip and carries the LGPL text', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'emc2-ffmpeg-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(join(dir, 'COPYING.LGPLv2.1'), 'GNU LESSER GENERAL PUBLIC LICENSE\r\nVersion 2.1\r\n');
  const notice = ffmpegNotice(dir);
  assert.ok(notice.includes(`ffmpeg ${FFMPEG_VERSION} (tools/ffmpeg/ffmpeg.exe), LGPL-2.1-or-later`));
  assert.match(notice, /-ffmpeg-source\.zip next to this release/);
  assert.match(notice, /GNU LESSER GENERAL PUBLIC LICENSE\nVersion 2\.1\n/);
});

test('a release with the binary needs the exact source tarball', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'emc2-ffmpeg-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  assert.throws(() => ffmpegSourceFiles(dir, dir, dir), /source must too/);
  writeFileSync(join(dir, TARBALL), 'not the release');
  assert.throws(() => ffmpegSourceFiles(dir, dir, dir), /not the pinned/);
});

test('Linux: the same components with the libopenh264 wrapper, the run path $ORIGIN, and still LGPL-2.1-or-later', () => {
  const args = configureArgs('/x', 'linux');
  assert.deepEqual(componentsFor('linux').encoder, ['libopenh264']);
  assert.deepEqual({ ...componentsFor('linux'), encoder: [] }, { ...COMPONENTS, encoder: [] }, 'nothing else differs');
  assert.ok(args.includes('--enable-libopenh264') && args.includes('--enable-encoder=libopenh264'));
  assert.ok(!args.some((a) => /mediafoundation|d3d11va|ldflags=-static/.test(a)), 'no Windows parts, no static glibc');
  assert.ok(args.includes(`--extra-ldflags=${RPATH_ORIGIN}`));
  assert.equal(RPATH_ORIGIN, '-Wl,-rpath,\\\\\\$\\$ORIGIN', 'the form that reached the linker as $ORIGIN on the build host');
  assert.doesNotThrow(() => assertLgpl21(args));
  assert.deepEqual(configureArgs('/x'), configureArgs('/x', 'win32'), 'Windows stays the default');
  assert.equal(ffmpegName('linux'), 'ffmpeg');
  assert.equal(ffmpegName('win32'), 'ffmpeg.exe');
});

test('Linux: the notice adds OpenH264\'s BSD-2-Clause text and Cisco\'s licence with the credit', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'emc2-ffmpeg-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  writeFileSync(join(dir, 'COPYING.LGPLv2.1'), 'GNU LESSER GENERAL PUBLIC LICENSE\n');
  const notice = ffmpegNotice(dir, 'linux');
  assert.ok(notice.includes(`ffmpeg ${FFMPEG_VERSION} (tools/ffmpeg/ffmpeg), LGPL-2.1-or-later`));
  assert.match(notice, /Redistribution and use in source and binary forms/);
  assert.match(notice, /About The Cisco-Provided Binary of OpenH264 Video Codec/);
  assert.match(notice, /OpenH264 Video Codec provided by Cisco Systems, Inc\./);
  assert.match(notice, /install-openh264\.sh/);
  assert.ok(!ffmpegNotice(dir).includes('Cisco'), 'the Windows notice is unchanged');
});

test('Linux: the headers are checked against their pins, and the source zip carries them', (t) => {
  const dir = mkdtempSync(join(tmpdir(), 'emc2-ffmpeg-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  assert.throws(() => checkOpenH264Headers(dir), /codec_api\.h not found/);
  mkdirSync(join(dir, 'wels'));
  for (const name of Object.keys(OPENH264_HEADERS)) writeFileSync(join(dir, ...name.split('/')), 'x');
  assert.throws(() => checkOpenH264Headers(dir), /is not OpenH264 2\.7\.0's/);
  assert.equal(Object.keys(OPENH264_HEADERS).length, 5);
  for (const sum of Object.values(OPENH264_HEADERS)) assert.match(sum, /^[0-9a-f]{64}$/);
  assert.match(openh264Pc('/w/oh'), /^prefix=\/w\/oh\n[\s\S]*Version: 2\.7\.0\nLibs: -L\$\{libdir\} -lopenh264\n/);
});
