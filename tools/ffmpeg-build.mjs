// Builds the minimal LGPL ffmpeg that ECore runs to convert MPEG-2 FMV to H.264 (CR-0045, ADR-0057 point 8).
// It uses one pinned, unmodified ffmpeg release, checks its SHA-256, and configures only what the conversion
// needs: the MPEG-TS demuxer and muxer, the MPEG-2 decoder, Windows' own H.264 encoder (h264_mf, owner VN A),
// the pipe protocol and the few filters the ffmpeg program needs. No GPL, non-free or LGPL-3.0 parts.
//
// On Linux (CR-0066, M12 B3) the H.264 encoder is ffmpeg's libopenh264 wrapper, built against OpenH264's API headers
// (BSD-2-Clause) and linked against Cisco's binary on the build host; the binary is never shipped. ffmpeg finds it
// beside itself ($ORIGIN), under its soname, where the release's install-openh264.sh puts it.
//
// Usage (Windows, with MSYS2 and its MinGW-w64 GCC, make and pkgconf; owner WK A):
//   node tools/ffmpeg-build.mjs [--source <folder with the tarball>] [--msys <MSYS2 root>] [--jobs N]
// Usage (Linux, with gcc, make and pkgconf; CR-0045 point 4):
//   node tools/ffmpeg-build.mjs [--source <folder>] [--openh264-headers <folder>] [--openh264 <folder>] [--jobs N]
//   --openh264-headers  the pinned headers wels/*.h and LICENSE (default EMCC_BUILD_DIR/openh264-<version>; owner AWY A)
//   --openh264          the folder with Cisco's libopenh264.so.<N> (default EMCC_BUILD_DIR/openh264;
//                       ./install-openh264.sh --dest <folder>, owner AWX A)
// Output: tools/ffmpeg/out/ (ignored by git): ffmpeg.exe or ffmpeg, BUILD.txt (version, configure line, toolchain),
// COPYING.LGPLv2.1. The tarball is downloaded beforehand, with the owner's approval (CR-0045 point 2).
import { createHash } from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { chmodSync, copyFileSync, existsSync, mkdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { cpus } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { OPENH264_FILE, OPENH264_SO_SHA256, OPENH264_SONAME, OPENH264_URL, OPENH264_VERSION } from './openh264.mjs';

/** The pinned release (owner WI A: the newest 9.0.x; 9.0.3 for CVE-2026-145314, owner AUB A and AUD A, M12), its tarball and the tarball's SHA-256 (checked against the release key). */
export const FFMPEG_VERSION = '9.0.3';
export const TARBALL = `ffmpeg-${FFMPEG_VERSION}.tar.xz`;
export const TARBALL_SHA256 = 'ca9648b3add91f598ae8fecdddc18d8e58adc210efff22fd14a3ed39664aa7da';
/** The key whose signature (ffmpeg-9.0.3.tar.xz.asc) was checked by hand before the hash was pinned: FFmpeg release signing key. */
export const RELEASE_KEY = 'FCF9 86EA 15E6 E293 A564 4F10 B432 2F04 D676 58D8';

/** A fixed install prefix, so the configure line and the binary name no machine's folders (installed under DESTDIR). */
export const PREFIX = '/opt/emcc-ffmpeg';

/** What the conversion and the raw-picture encoder need, and nothing else (CR-0045 point 2, CR-0053). */
export const COMPONENTS = {
  demuxer: ['mpegts', 'rawvideo'],
  muxer: ['mpegts', 'h264'],
  decoder: ['mpeg2video', 'rawvideo'],
  encoder: ['h264_mf'],
  parser: ['mpegvideo', 'h264'],
  bsf: ['h264_mp4toannexb', 'h264_metadata'],
  protocol: ['pipe'],
  filter: ['buffer', 'buffersink', 'format', 'scale', 'null', 'abuffer', 'abuffersink', 'anull', 'aformat', 'aresample'],
};

/** OpenH264's API headers and licence that ffmpeg's wrapper is built against (owner AWY A), from Cisco's repository at the tag. */
export const OPENH264_SOURCE = `https://raw.githubusercontent.com/cisco/openh264/v${OPENH264_VERSION}/`;
export const OPENH264_HEADERS = {
  'wels/codec_api.h': '21f29b20c24f7c7946f2e243d0bc2532fb3542f6c28af338209477e70d9036c9',
  'wels/codec_app_def.h': 'a40581a24263866dca19911928f7bc4eb354ff78d9dd56dbf0f55fc4fd923726',
  'wels/codec_def.h': 'f974d269b5935e8dc7265b8bfc02f60e5185b4d6165d30541d2758a4506f1979',
  'wels/codec_ver.h': '7064ce53c15b1ed4295740a01293865c3306c23845562fe40bb11c1cea481f36',
  LICENSE: 'dd5c1c9668512530fa5a96e4c29ac4033d70a7eeb0eed7a42fddb6dd794ebdbb',
};

/** The components for a platform: as COMPONENTS, with Linux's encoder the libopenh264 wrapper (CR-0066). */
export function componentsFor(platform) {
  return platform === 'linux' ? { ...COMPONENTS, encoder: ['libopenh264'] } : COMPONENTS;
}

/** The ffmpeg program's file name on a platform. */
export function ffmpegName(platform = process.platform) {
  return platform === 'win32' ? 'ffmpeg.exe' : 'ffmpeg';
}

/**
 * The run path that makes ffmpeg load Cisco's library from its own folder, written so that it survives configure's
 * own evaluation, make and the shell that links: ffbuild/config.mak gets \$$ORIGIN, the linker $ORIGIN.
 */
export const RPATH_ORIGIN = '-Wl,-rpath,\\\\\\$\\$ORIGIN';

/** The configure arguments: everything off, then the components; Media Foundation for h264_mf, OpenH264 on Linux. */
export function configureArgs(prefix, platform = 'win32') {
  if (platform === 'linux') {
    const args = [
      `--prefix=${prefix}`,
      '--disable-everything',
      '--disable-autodetect',
      '--disable-doc',
      '--disable-programs',
      '--enable-ffmpeg',
      '--disable-network',
      '--disable-debug',
      '--disable-x86asm',
      '--enable-libopenh264', // the wrapper (LGPL); Cisco's binary is loaded at run time, never shipped (CR-0066)
      '--enable-static',
      '--disable-shared',
      `--extra-ldflags=${RPATH_ORIGIN}`,
    ];
    for (const [kind, names] of Object.entries(componentsFor('linux'))) args.push(`--enable-${kind}=${names.join(',')}`);
    return args;
  }
  const args = [
    `--prefix=${prefix}`,
    '--disable-everything',
    '--disable-autodetect', // only what is named here; nothing the build machine happens to have
    '--disable-doc',
    '--disable-programs',
    '--enable-ffmpeg',
    '--disable-network',
    '--disable-debug',
    '--disable-x86asm', // no NASM in the toolchain; the C decoder is fast enough for a few streams (S9)
    '--enable-mediafoundation',
    '--enable-d3d11va', // h264_mf's source needs the D3D11 types (Windows' own headers); no hardware decoding is used
    '--enable-static',
    '--disable-shared',
    '--extra-ldflags=-static', // no MinGW runtime DLLs beside ffmpeg.exe; Media Foundation is Windows' own
  ];
  for (const [kind, names] of Object.entries(COMPONENTS)) args.push(`--enable-${kind}=${names.join(',')}`);
  return args;
}

/** Throws unless the arguments keep the build LGPL-2.1-or-later (CLAUDE.md section 4, CR-0045 point 1). */
export function assertLgpl21(args) {
  for (const bad of ['--enable-gpl', '--enable-nonfree', '--enable-version3']) {
    if (args.includes(bad)) throw new Error(`${bad} is not allowed (CR-0045): the build must stay LGPL-2.1-or-later`);
  }
}

export function sha256(file) {
  return createHash('sha256').update(readFileSync(file)).digest('hex');
}

/** A Windows path as MSYS2's bash sees it (C:\a\b → /c/a/b). */
export function msysPath(p) {
  return p.replace(/\\/g, '/').replace(/^([A-Za-z]):/, (_, d) => `/${d.toLowerCase()}`);
}

/** Where the build puts its output, and where the release looks for it. */
export function ffmpegOutDir(root) {
  return join(root, 'tools', 'ffmpeg', 'out');
}

/**
 * The folder outside the repository that holds what the builds download (ffmpeg's tarball, procrun):
 * EMCC_BUILD_DIR, else `emc2-build` next to the repository's folder.
 */
export const BUILD_DIR = process.env.EMCC_BUILD_DIR || fileURLToPath(new URL('../../emc2-build', import.meta.url));

/** The default folder of the downloaded tarball. */
export const DEFAULT_SOURCE_DIR = join(BUILD_DIR, 'ffmpeg');

/** The default folders, below BUILD_DIR, of OpenH264's pinned headers and of Cisco's binary on the Linux build host. */
export const DEFAULT_OPENH264_HEADERS = join(BUILD_DIR, `openh264-${OPENH264_VERSION}`);
export const DEFAULT_OPENH264_LIB = join(BUILD_DIR, 'openh264');

const TEXTS = fileURLToPath(new URL('./third-party-texts/', import.meta.url));

/**
 * The third-party notice for the shipped ffmpeg: what it is, where its source is, and the LGPL-2.1 text. On Linux
 * also OpenH264's: the headers' BSD-2-Clause text, and Cisco's licence for its binary, which the admin installs and
 * which is reproduced wherever licensing information is shown (CR-0066 point 4, condition d).
 */
export function ffmpegNotice(outDir, platform = 'win32') {
  const linux = platform === 'linux';
  return [
    '',
    '='.repeat(78),
    `ffmpeg ${FFMPEG_VERSION} (tools/ffmpeg/${ffmpegName(platform)}), LGPL-2.1-or-later (${linux ? 'CR-0045, CR-0066' : 'CR-0045'})`,
    'Copyright (c) the FFmpeg developers, https://ffmpeg.org/',
    'A minimal build of the unmodified release, run by emcc as a separate program to convert MPEG-2 video.',
    'Its complete source, with the build script and the configure line (tools/ffmpeg/BUILD.txt), ships as',
    '<release name>-ffmpeg-source.zip next to this release.',
    '-'.repeat(78),
    readFileSync(join(outDir, 'COPYING.LGPLv2.1'), 'utf8').replace(/\r?\n/g, '\n'),
    ...(linux ? [
      '',
      '='.repeat(78),
      `OpenH264 ${OPENH264_VERSION}: the API headers ffmpeg's libopenh264 wrapper is built against, BSD-2-Clause`,
      'https://github.com/cisco/openh264. The library itself is not part of this release: see below.',
      '-'.repeat(78),
      readFileSync(join(TEXTS, 'openh264-bsd-2-clause.txt'), 'utf8').replace(/\r?\n/g, '\n'),
      '',
      '='.repeat(78),
      `Cisco's OpenH264 binary (${OPENH264_SONAME}), not shipped with emcc: the admin installs it with install-openh264.sh`,
      `or by hand from ${OPENH264_URL}. OpenH264 Video Codec provided by Cisco Systems, Inc.`,
      "Cisco's licence for its binary (https://www.openh264.org/BINARY_LICENSE.txt):",
      '-'.repeat(78),
      readFileSync(join(TEXTS, 'openh264-cisco-binary-license.txt'), 'utf8').replace(/\r?\n/g, '\n'),
    ] : []),
  ].join('\n');
}

/**
 * The files of the source zip that the LGPL asks for: the exact tarball, the build script and BUILD.txt.
 * Throws when the tarball is missing or not the pinned one, since a release with the binary needs its source.
 */
export function ffmpegSourceFiles(root, sourceDir, outDir, platform = 'win32', headersDir = DEFAULT_OPENH264_HEADERS) {
  const tarball = join(sourceDir, TARBALL);
  if (!existsSync(tarball)) throw new Error(`ffmpeg ships, so its source must too: ${tarball} not found`);
  if (sha256(tarball) !== TARBALL_SHA256) throw new Error(`${tarball} is not the pinned ${TARBALL}`);
  const files = [
    [tarball, TARBALL],
    [join(root, 'tools', 'ffmpeg-build.mjs'), 'ffmpeg-build.mjs'],
    [join(outDir, 'BUILD.txt'), 'BUILD.txt'],
  ];
  if (platform === 'linux') {
    checkOpenH264Headers(headersDir);
    files.push([join(root, 'tools', 'openh264.mjs'), 'openh264.mjs']);
    for (const name of Object.keys(OPENH264_HEADERS)) files.push([join(headersDir, ...name.split('/')), `openh264-${OPENH264_VERSION}/${name}`]);
  }
  return files;
}

/** Throws unless the folder holds OpenH264's pinned headers and licence (owner AWY A). */
export function checkOpenH264Headers(dir) {
  for (const [name, sum] of Object.entries(OPENH264_HEADERS)) {
    const file = join(dir, ...name.split('/'));
    if (!existsSync(file)) throw new Error(`OpenH264's ${name} not found in ${dir} (from ${OPENH264_SOURCE}${name === 'LICENSE' ? '' : 'codec/api/'}${name})`);
    if (sha256(file) !== sum) throw new Error(`${file} is not OpenH264 ${OPENH264_VERSION}'s ${name}`);
  }
}

function parseArgs(argv) {
  const opts = { source: DEFAULT_SOURCE_DIR, msys: 'C:\\msys64', jobs: Math.max(1, cpus().length - 1),
    headers: DEFAULT_OPENH264_HEADERS, openh264: DEFAULT_OPENH264_LIB };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--source') opts.source = argv[++i];
    else if (a === '--msys') opts.msys = argv[++i];
    else if (a === '--jobs') opts.jobs = Number(argv[++i]);
    else if (a === '--openh264-headers') opts.headers = argv[++i];
    else if (a === '--openh264') opts.openh264 = argv[++i];
    else throw new Error(`unknown argument ${a}`);
  }
  return opts;
}

function main() {
  if (process.platform === 'linux') return mainLinux();
  if (process.platform !== 'win32') throw new Error('ffmpeg is built on Windows (h264_mf) or Linux (OpenH264, CR-0066)');
  const opts = parseArgs(process.argv.slice(2));
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const out = ffmpegOutDir(root);
  const work = join(root, 'tools', 'ffmpeg', 'work');
  const bash = join(opts.msys, 'usr', 'bin', 'bash.exe');
  const tarball = join(opts.source, TARBALL);
  if (!existsSync(bash)) throw new Error(`MSYS2 not found: ${bash}`);
  if (!existsSync(tarball)) throw new Error(`source not found: ${tarball} (download it first, with the owner's approval)`);
  const sum = sha256(tarball);
  if (sum !== TARBALL_SHA256) throw new Error(`${TARBALL}: SHA-256 ${sum}, expected ${TARBALL_SHA256}`);

  const args = configureArgs(PREFIX);
  assertLgpl21(args);
  rmSync(work, { recursive: true, force: true });
  rmSync(out, { recursive: true, force: true });
  mkdirSync(work, { recursive: true });
  mkdirSync(out, { recursive: true });

  const src = `${msysPath(work)}/ffmpeg-${FFMPEG_VERSION}`;
  const quoted = args.map((a) => `'${a}'`).join(' ');
  const script = [
    'set -e',
    `cd '${msysPath(work)}'`,
    `tar -xJf '${msysPath(tarball)}'`,
    `cd '${src}'`,
    `./configure ${quoted}`,
    `make -j${opts.jobs}`,
    `make install DESTDIR='${msysPath(join(work, 'install'))}'`,
    'echo "gcc: $(gcc --version | head -1)"',
    'echo "make: $(make --version | head -1)"',
    'echo "pkgconf: $(pkgconf --version)"',
    'echo "diffutils: $(cmp --version | head -1)"',
  ].join(' && ');
  const env = { ...process.env, MSYSTEM: 'MINGW64', CHERE_INVOKING: '1', SOURCE_DATE_EPOCH: '0' };
  const r = spawnSync(bash, ['-lc', script], { cwd: work, env, encoding: 'utf8', maxBuffer: 256 * 1024 * 1024 });
  const log = (r.stdout ?? '') + (r.stderr ?? '');
  writeFileSync(join(work, 'build.log'), log);
  if (r.status !== 0) throw new Error(`the build failed (exit ${r.status}); see ${join(work, 'build.log')}`);

  const exe = join(work, 'install', ...PREFIX.split('/').filter(Boolean), 'bin', 'ffmpeg.exe');
  copyFileSync(exe, join(out, 'ffmpeg.exe'));
  copyFileSync(join(work, `ffmpeg-${FFMPEG_VERSION}`, 'COPYING.LGPLv2.1'), join(out, 'COPYING.LGPLv2.1'));
  const tools = log.split('\n').filter((l) => /^(gcc|make|pkgconf|diffutils): /.test(l));
  writeFileSync(join(out, 'BUILD.txt'), [
    `ffmpeg ${FFMPEG_VERSION}, built for emcc (CR-0045): unmodified source ${TARBALL}, SHA-256 ${TARBALL_SHA256}.`,
    `The tarball's signature was checked against the FFmpeg release signing key ${RELEASE_KEY} before its hash was pinned.`,
    'Licence: LGPL-2.1-or-later (COPYING.LGPLv2.1). No GPL, non-free or LGPL-3.0 parts.',
    'Its source ships as a zip next to the release. To use your own build, replace ffmpeg.exe with one that has',
    'the same components; ECore runs it as a separate process through pipes only.',
    '',
    `configure ${args.join(' ')}`,
    '',
    'Toolchain (MSYS2 MINGW64):',
    ...tools.map((t) => `  ${t}`),
    `ffmpeg.exe SHA-256: ${sha256(join(out, 'ffmpeg.exe'))}`,
    '',
  ].join('\r\n'));
  console.log(`ffmpeg ${FFMPEG_VERSION} built: ${join(out, 'ffmpeg.exe')}`);
}

/** The pkg-config file that lets configure find OpenH264's headers and Cisco's library (linked under its soname). */
export function openh264Pc(prefix) {
  return [
    `prefix=${prefix}`,
    'includedir=${prefix}/include',
    'libdir=${prefix}/lib',
    '',
    'Name: openh264',
    `Description: OpenH264 ${OPENH264_VERSION}: its API headers (BSD-2-Clause) and Cisco's binary, for the link only`,
    `Version: ${OPENH264_VERSION}`,
    'Libs: -L${libdir} -lopenh264',
    'Cflags: -I${includedir}',
    '',
  ].join('\n');
}

function mainLinux() {
  const opts = parseArgs(process.argv.slice(2));
  const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  const out = ffmpegOutDir(root);
  const work = join(root, 'tools', 'ffmpeg', 'work');
  const tarball = join(opts.source, TARBALL);
  if (!existsSync(tarball)) throw new Error(`source not found: ${tarball} (download it first, with the owner's approval)`);
  const sum = sha256(tarball);
  if (sum !== TARBALL_SHA256) throw new Error(`${TARBALL}: SHA-256 ${sum}, expected ${TARBALL_SHA256}`);
  checkOpenH264Headers(opts.headers);
  const lib = join(opts.openh264, OPENH264_SONAME);
  if (!existsSync(lib)) throw new Error(`Cisco's ${OPENH264_SONAME} not found in ${opts.openh264}: ./install-openh264.sh --dest ${opts.openh264}`);
  const libSum = sha256(lib);
  if (libSum !== OPENH264_SO_SHA256) throw new Error(`${lib}: SHA-256 ${libSum}, not Cisco's ${OPENH264_FILE} (${OPENH264_SO_SHA256})`);

  const args = configureArgs(PREFIX, 'linux');
  assertLgpl21(args);
  rmSync(work, { recursive: true, force: true });
  rmSync(out, { recursive: true, force: true });
  const oh = join(work, 'openh264');
  mkdirSync(join(oh, 'include', 'wels'), { recursive: true });
  mkdirSync(join(oh, 'lib', 'pkgconfig'), { recursive: true });
  mkdirSync(out, { recursive: true });
  for (const name of Object.keys(OPENH264_HEADERS).filter((n) => n.startsWith('wels/'))) {
    copyFileSync(join(opts.headers, ...name.split('/')), join(oh, 'include', ...name.split('/')));
  }
  copyFileSync(lib, join(oh, 'lib', OPENH264_SONAME));
  symlinkSync(OPENH264_SONAME, join(oh, 'lib', 'libopenh264.so'));
  writeFileSync(join(oh, 'lib', 'pkgconfig', 'openh264.pc'), openh264Pc(oh));

  const src = join(work, `ffmpeg-${FFMPEG_VERSION}`);
  const quoted = args.map((a) => `'${a}'`).join(' ');
  const script = [
    'set -e',
    `cd '${work}'`,
    `tar -xJf '${tarball}'`,
    `cd '${src}'`,
    `./configure ${quoted}`,
    `make -j${opts.jobs}`,
    `make install DESTDIR='${join(work, 'install')}'`,
    'echo "gcc: $(gcc --version | head -1)"',
    'echo "make: $(make --version | head -1)"',
    'echo "pkgconf: $(pkgconf --version)"',
    'echo "glibc: $(ldd --version | head -1)"',
    'echo "system: $(. /etc/os-release && echo "$PRETTY_NAME")"',
  ].join(' && ');
  const env = { ...process.env, PKG_CONFIG_PATH: join(oh, 'lib', 'pkgconfig'), SOURCE_DATE_EPOCH: '0' };
  const r = spawnSync('bash', ['-c', script], { cwd: work, env, encoding: 'utf8', maxBuffer: 256 * 1024 * 1024 });
  const log = (r.stdout ?? '') + (r.stderr ?? '');
  writeFileSync(join(work, 'build.log'), log);
  if (r.status !== 0) throw new Error(`the build failed (exit ${r.status}); see ${join(work, 'build.log')}`);

  const exe = join(out, 'ffmpeg');
  copyFileSync(join(work, 'install', ...PREFIX.split('/').filter(Boolean), 'bin', 'ffmpeg'), exe);
  chmodSync(exe, 0o755);
  copyFileSync(join(src, 'COPYING.LGPLv2.1'), join(out, 'COPYING.LGPLv2.1'));
  checkLinkedToOpenH264(exe);
  smokeEncode(exe, lib, work);

  const tools = log.split('\n').filter((l) => /^(gcc|make|pkgconf|glibc|system): /.test(l));
  writeFileSync(join(out, 'BUILD.txt'), [
    `ffmpeg ${FFMPEG_VERSION}, built for emcc on Linux (CR-0045, CR-0066): unmodified source ${TARBALL}, SHA-256 ${TARBALL_SHA256}.`,
    `The tarball's signature was checked against the FFmpeg release signing key ${RELEASE_KEY} before its hash was pinned.`,
    'Licence: LGPL-2.1-or-later (COPYING.LGPLv2.1). No GPL, non-free or LGPL-3.0 parts.',
    'Its source ships as a zip next to the release. To use your own build, replace ffmpeg with one that has',
    'the same components, or set emc2.conversions.ffmpeg; ECore runs it as a separate process through pipes only.',
    '',
    `H.264 encoder: ffmpeg's libopenh264 wrapper, built against OpenH264 ${OPENH264_VERSION}'s API headers (BSD-2-Clause).`,
    "It needs Cisco's OpenH264 binary, which emcc does not ship. ffmpeg loads it from its own folder as:",
    `  ${OPENH264_SONAME}`,
    `Cisco's file: ${OPENH264_URL}`,
    `SHA-256 of the unpacked library (Cisco's published value): ${OPENH264_SO_SHA256}`,
    'Install it with ../../install-openh264.sh. OpenH264 Video Codec provided by Cisco Systems, Inc.',
    'Without it, ffmpeg cannot start, and emcc reports the converter as unavailable.',
    '',
    `configure ${args.join(' ')}`,
    `(${RPATH_ORIGIN.replace(/^-Wl,-rpath,/, '')} is escaped for configure, make and the shell: the run path is $ORIGIN)`,
    '',
    'Toolchain:',
    ...tools.map((t) => `  ${t}`),
    `ffmpeg SHA-256: ${sha256(exe)}`,
    '',
  ].join('\n'));
  console.log(`ffmpeg ${FFMPEG_VERSION} built: ${exe} (needs ${OPENH264_SONAME} beside it)`);
}

/** Throws unless the program needs Cisco's library by its soname and finds it in its own folder. */
function checkLinkedToOpenH264(exe) {
  const r = spawnSync('readelf', ['-d', exe], { encoding: 'utf8' });
  if (r.status !== 0) throw new Error(`readelf failed on ${exe}`);
  if (!r.stdout.includes(`[${OPENH264_SONAME}]`)) throw new Error(`${exe} does not need ${OPENH264_SONAME}`);
  if (!/R(UN)?PATH\)\s+Library r(un)?path: \[\$ORIGIN\]/.test(r.stdout)) throw new Error(`${exe}'s run path is not $ORIGIN:\n${r.stdout}`);
}

/** Encodes a second of grey frames with the library beside the program and an empty environment, as ECore runs it. */
function smokeEncode(exe, lib, work) {
  const dir = join(work, 'smoke');
  mkdirSync(dir, { recursive: true });
  copyFileSync(exe, join(dir, 'ffmpeg'));
  chmodSync(join(dir, 'ffmpeg'), 0o755);
  copyFileSync(lib, join(dir, OPENH264_SONAME));
  const frames = Buffer.alloc(320 * 240 * 3 / 2 * 25, 128);
  const r = spawnSync(join(dir, 'ffmpeg'), ['-hide_banner', '-loglevel', 'error', '-f', 'rawvideo', '-pix_fmt', 'yuv420p', '-s', '320x240',
    '-r', '25', '-i', 'pipe:0', '-c:v', 'libopenh264', '-f', 'h264', 'pipe:1'], { cwd: dir, env: {}, input: frames, maxBuffer: 64 * 1024 * 1024 });
  if (r.status !== 0 || r.stdout.length === 0) throw new Error(`the smoke encode failed (exit ${r.status}): ${r.stderr}`);
  if (r.stdout.readUInt32BE(0) !== 1) throw new Error('the smoke encode did not write an H.264 stream');
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { main(); } catch (e) { console.error(e.message); process.exit(1); }
}
