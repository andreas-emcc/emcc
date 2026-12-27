// Quick run: @release @plugin-fmv @plugin-uav-simulation @streams
// Quick run of this file alone, on the Linux test host, with an unpacked Linux release (Cisco's library installed in it
// by ./install-openh264.sh, or named by EMC2_OPENH264_LIBRARY) and the ESA's DTED:
//   export EMC2_RELEASE_DIR=<the unpacked release folder> EMC2_EXTERNAL_ROOT=<the ESA's external services folder>
//   node tests/integration/run.mjs --skip-build -- specs/release/linux-converter.spec.ts
import { appendFileSync, copyFileSync, existsSync, mkdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { externalPath } from '../../lib/external.mjs';
import { LiveClient } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import { withOwnServers } from '../../lib/own-server';
import { freeUdpPort } from '../../lib/udp-peer.mjs';
import { flyCamera, fmvSettings, json, makeImagery, type State, terrainGround } from '../../lib/uav';

// M12 T7 (point 13; CR-0066, C8): the Linux release's converter with Cisco's OpenH264 library and without it. The
// release's ffmpeg is linked against libopenh264.so.<N>, which emcc does not ship: ECore runs it only when the library
// beside it has the SHA-256 that tools/ffmpeg/BUILD.txt names and emc2.conversions.openh264 is on. Each state is a
// copy of the release's tools/ffmpeg/ (ffmpeg and BUILD.txt) in the test's own folder, named by
// --emc2.conversions.ffmpeg, so the release itself is never changed:
// - with the library: the Monitor's core.converter names the encoder libopenh264 and Cisco's credit, no problem;
// - without it: every conversion and encoder unavailable, "is not installed: run install-openh264.sh …";
// - another file in its place (the library with one byte more): "its SHA-256 differs";
// - the library there but emc2.conversions.openh264=false: "turned off".
// The camera without the library: a uav-simulation camera sending to fmv's output link; the link's encoder fails as
// UNAVAILABLE with the reason, which the Monitor lists, and the camera's output is not ready. (The camera with the
// library is fmv-bit-errors, fmv-model-softness, uav-end-to-end and m12-wall with EMC2_FMV_FFMPEG set to the release's
// ffmpeg.)
// Skipped, with the reason: not on Linux, without EMC2_RELEASE_DIR, a release without tools/ffmpeg/BUILD.txt, or
// without the library (in the release's tools/ffmpeg/ or EMC2_OPENH264_LIBRARY); the camera test also without the DTED.

test.describe.configure({ timeout: 300_000 });

const RELEASE = process.env.EMC2_RELEASE_DIR ?? '';
const TOOLS = join(RELEASE, 'tools', 'ffmpeg');
const BUILD_TXT = join(TOOLS, 'BUILD.txt');
/** The library's file name, as BUILD.txt names it (an indented libopenh264.so.<N> line). */
const SONAME = existsSync(BUILD_TXT) ? /^\s+(libopenh264\.so\.\d+)\s*$/m.exec(readFileSync(BUILD_TXT, 'utf8'))?.[1] ?? '' : '';
const LIBRARY = process.env.EMC2_OPENH264_LIBRARY ?? join(TOOLS, SONAME);
const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const CREDIT = 'OpenH264 Video Codec provided by Cisco Systems, Inc.';
const NOT_INSTALLED = /Cisco's OpenH264 library \S+libopenh264\.so\.\d+ is not installed: run install-openh264\.sh in emcc's folder, then restart emcc/;

function skipReason(): string | undefined {
  if (process.platform !== 'linux') return 'Cisco\'s library is the Linux release\'s';
  if (!RELEASE) return 'no EMC2_RELEASE_DIR (an unpacked Linux release)';
  if (!SONAME) return `the release has no tools/ffmpeg/BUILD.txt naming libopenh264 (${BUILD_TXT})`;
  if (!existsSync(LIBRARY)) return `no Cisco library at ${LIBRARY}: run ./install-openh264.sh --accept-cisco-license in a copy of the release, or set EMC2_OPENH264_LIBRARY`;
  return undefined;
}
const SKIP = skipReason();
test.skip(SKIP !== undefined, SKIP ?? '');

type Converter = { path: string; version: string; encoder: string | null; credit: string | null; problem: string | null; encoderProblem: string | null };

/** A copy of the release's tools/ffmpeg/ in `folder`: the library as it is, none, or another file in its place. */
function converterCopy(folder: string, library: 'right' | 'none' | 'other'): string {
  mkdirSync(folder, { recursive: true });
  copyFileSync(join(TOOLS, 'ffmpeg'), join(folder, 'ffmpeg')); // copyFileSync keeps the mode: executable
  copyFileSync(BUILD_TXT, join(folder, 'BUILD.txt'));
  if (library !== 'none') {
    copyFileSync(LIBRARY, join(folder, SONAME));
    if (library === 'other') appendFileSync(join(folder, SONAME), Buffer.from([0]));
  }
  return join(folder, 'ffmpeg');
}

async function converterOf(baseUrl: string): Promise<Converter> {
  const monitor = await (await fetch(`${baseUrl}/api/monitor`)).json();
  return monitor.core.converter as Converter;
}

test('the converter\'s four states (CR-0066, C8): with Cisco\'s library it encodes with libopenh264 and shows Cisco\'s credit; without it, with another file in its place, or turned off, every conversion and encoder is unavailable with the reason', async ({}, testInfo) => {
  await withOwnServers(testInfo, async (_folders, start) => {
    const cases: Array<{ name: string; library: 'right' | 'none' | 'other'; args?: string[]; expected: (ffmpeg: string) => object }> = [
      { name: 'with', library: 'right', expected: (ffmpeg) => ({ path: ffmpeg, version: expect.stringMatching(/^ffmpeg version /), encoder: 'libopenh264', credit: CREDIT, problem: null, encoderProblem: null }) },
      { name: 'without', library: 'none', expected: () => ({ encoder: null, credit: null, problem: expect.stringMatching(NOT_INSTALLED), encoderProblem: expect.stringMatching(NOT_INSTALLED) }) },
      { name: 'other', library: 'other', expected: () => ({ encoder: null, credit: null, problem: expect.stringMatching(/is not the one BUILD\.txt names \(its SHA-256 differs\): install it again with install-openh264\.sh/) }) },
      { name: 'off', library: 'right', args: ['--emc2.conversions.openh264=false'], expected: () => ({ encoder: null, credit: null, problem: expect.stringMatching(/Cisco's OpenH264 is turned off \(emc2\.conversions\.openh264=false\), and the converter needs it/) }) },
    ];
    for (const c of cases) {
      const ffmpeg = converterCopy(testInfo.outputPath(`converter-${c.name}`), c.library);
      const server = await start([`--emc2.conversions.ffmpeg=${ffmpeg}`, ...(c.args ?? [])]);
      const converter = await converterOf(server.baseUrl);
      testInfo.annotations.push({ type: `converter, ${c.name}`, description: JSON.stringify(converter) });
      expect.soft(converter, `the Monitor's converter, ${c.name} the library${c.args ? ` (${c.args.join(' ')})` : ''}`).toMatchObject(c.expected(ffmpeg));
      const log = readFileSync(server.logFile, 'utf8');
      if (c.library === 'right' && !c.args) expect.soft(log, 'the start\'s log line names the encoder and Cisco\'s credit').toContain(CREDIT);
      else expect.soft(log, 'the start\'s log says why, as a WARN').toMatch(/WARN.*Cisco's OpenH264/);
      await server.stop();
    }
  });
});

test('the camera without Cisco\'s library: fmv\'s output link\'s encoder fails as UNAVAILABLE with "is not installed", the Monitor lists it, and the camera\'s output is not ready', async ({ browser }, testInfo) => {
  test.skip(!existsSync(DTED), `no DTED at ${DTED} (EMC2_TERRAIN_DTED or the ESA's terrain/dted)`);
  const ffmpeg = converterCopy(testInfo.outputPath('converter-without'), 'none');
  await withM0(testInfo, browser, async ({ server }) => {
    const live = await LiveClient.open(server.baseUrl);
    try {
      await live.subscribe({ workspaces: ['*'] });
      const imagery = testInfo.outputPath('imagery');
      makeImagery(imagery);
      await terrainGround(server, DTED);
      const port = await freeUdpPort();
      const values = await fmvSettings(server, (v) => ({ ...v, imageryFolder: imagery, links: [{ name: 'ITA no library', direction: 'out', mode: 'udp', address: '127.0.0.1', port }] }));
      const outLink = (values.links as State[])[0];
      const { camera } = await flyCamera(server, live, outLink.id, { route: [[17.20, 62.40], [17.45, 62.40]], speed: 60, altitude: 750, azimuth: 90, depression: 30, fov: 20, mission: 'ITA T7' });
      const fmvEntry = async () => ((await json(server, 'GET', '/api/monitor')).plugins as State[]).find((p) => p.id === 'fmv')!;
      await expect.poll(async () => ((await fmvEntry()).conversions as State[]).find((c) => c.kind === 'encoder')?.state, { timeout: 30_000, message: 'the link\'s encoder in the Monitor' }).toBe('FAILED');
      const entry = await fmvEntry();
      const encoder = (entry.conversions as State[]).find((c) => c.kind === 'encoder')!;
      testInfo.annotations.push({ type: 'fmv in the Monitor', description: JSON.stringify({ state: entry.state, detail: entry.detail, conversions: entry.conversions }) });
      expect(encoder.detail, 'with its reason').toMatch(/^UNAVAILABLE: /);
      expect(encoder.detail).toMatch(NOT_INSTALLED);
      const cam = await camera();
      testInfo.annotations.push({ type: 'the camera', description: JSON.stringify({ state: cam.state, outputState: cam.outputState, outputDetail: cam.outputDetail, sent: cam.sent, notSent: cam.notSent }) });
      expect(cam.outputState, 'the camera\'s output link').not.toBe('ready');
    } finally {
      await live.close();
    }
  }, { serverArgs: [`--emc2.conversions.ffmpeg=${ffmpeg}`] });
});
