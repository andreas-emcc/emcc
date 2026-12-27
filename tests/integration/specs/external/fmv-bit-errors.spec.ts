// Quick run: @plugin-fmv @plugin-uav-simulation @streams
// Quick run of this file alone (needs an ffmpeg with h264_mf, the ESA's Sundsvall DTED and an installed Edge or Chrome):
//   $env:EMC2_FMV_FFMPEG = '<an ffmpeg.exe, e.g. tools\ffmpeg\out\ffmpeg.exe of a checkout that built it>'
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'   (or EMC2_TERRAIN_DTED = '<a DTED folder>')
//   node tests/integration/run.mjs --skip-build -- specs/external/fmv-bit-errors.spec.ts
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type Browser, type Page } from '@playwright/test';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { inverse } from '../../lib/geodesy.mjs';
import { LiveClient } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import { freeUdpPort } from '../../lib/udp-peer.mjs';
import { flyCamera, fmvSettings, installedBrowser, json, latest, makeImagery, startTap, states, type AccessUnit, type State, terrainGround } from '../../lib/uav';

// M10 T4, bit errors (F5; ADR-0066 point 2 as amended by the owner, AFV: drawn into the picture, the stream never
// damaged; the fmv brief's function 29 and criterion 46): M9 T2's set-up (a uav-simulation camera on a simulator track
// over Sundsvall, fmv's output link over the DTED and a grey imagery set of the test's own, to the test's outside
// receiver on loopback, which passes the stream on to an input link of the same server), with the output link's bit
// errors on: an event every 4 ± 1 s, 10 runs of blocks each, seed 4609, keyframes every 2 s.
// - The receiver: a healthy stream throughout: whole datagrams, no continuity gap, every PES header, PTS rising by a
//   picture's time, the random access indicator exactly on the IDR pictures (each with its SPS and PPS), PAT and PMT, and
//   every ST 0601 set's checksum right, a set per picture.
// - A third-party player (the owner, in the ITA's session: the browser's own H.264 decoder, WebCodecs, not emcc's
//   player): the receiver's recording decodes without an error, a picture per access unit. Flat green blocks (about
//   a third of the runs; the imagery is grey, so any block well off grey is one) appear on a picture that is not a
//   keyframe, stay on every picture after it, and are gone on the next keyframe; the events are 3 s apart at least.
//   The displaced-copy runs are not told apart from the grey picture: only the green ones are checked.
// - emcc's own player: the FMV window plays the input link 30 s on, without a player error, showing green blocks at
//   times and a clean picture at others, while the input link's camera symbol keeps moving from the KLV.
// - fmv's Monitor entry counts the events.
// The keyframe checks are soft, so a run with the keyframes wrong still reports the rest.
// Skipped, with the reason, without EMC2_FMV_FFMPEG, the DTED or an installed Edge or Chrome. About 2.5 minutes.

test.describe.configure({ timeout: 600_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const OUT_LINK = 'ITA bit errors out';
const IN_LINK = 'ITA bit errors in';
const IN_SOURCE = 'ita-bit-errors-in'; // the input link's objects' data source: its name in lower case, other characters as hyphens
const BIT_ERRORS = { enabled: true, every: 4, jitter: 1, blocks: 10, seed: 4609 };
const KEYFRAME_SECONDS = 2;
const WATCH_MS = 30_000;
const FLIGHT = { route: [[17.20, 62.40], [17.45, 62.40]] as [number, number][], speed: 60, altitude: 750, azimuth: 90, depression: 30, fov: 20, mission: 'ITA T4' };

type Decoded = { index: number; green: number };
type Sample = { time: number; green: number };

/** The avc1 codec string from an IDR access unit's SPS (profile, constraints, level). */
function codecOf(unit: AccessUnit): string {
  const es = unit.data!;
  for (let i = 0; i + 7 < es.length; i++) {
    if (es[i] === 0 && es[i + 1] === 0 && es[i + 2] === 1 && (es[i + 3] & 0x1f) === 7) {
      return `avc1.${[es[i + 4], es[i + 5], es[i + 6]].map((b) => b.toString(16).padStart(2, '0')).join('')}`;
    }
  }
  throw new Error('no SPS in the IDR access unit');
}

/**
 * Decodes the access units with the browser's own H.264 decoder (WebCodecs' VideoDecoder, in software), in a page of
 * the server's origin (a secure context), and counts each picture's flat green 16 x 16 blocks: the mean chroma of its
 * 8 x 8 chroma samples both well below grey (fmv draws them at Cb 80, Cr 72).
 */
async function decode(page: Page, units: AccessUnit[], codec: string): Promise<{ frames: Decoded[]; errors: string[]; format: string }> {
  await page.evaluate(({ codec }) => {
    const w = window as any;
    w.itaFrames = [];
    w.itaErrors = [];
    w.itaPending = [];
    w.itaFormat = '';
    const green = (data: Uint8Array, layout: { offset: number; stride: number }[], format: string, width: number, height: number) => {
      let n = 0;
      for (let by = 0; by < height / 16; by++) {
        for (let bx = 0; bx < width / 16; bx++) {
          let u = 0;
          let v = 0;
          for (let y = by * 8; y < by * 8 + 8; y++) {
            for (let x = bx * 8; x < bx * 8 + 8; x++) {
              if (format === 'NV12') {
                u += data[layout[1].offset + y * layout[1].stride + 2 * x];
                v += data[layout[1].offset + y * layout[1].stride + 2 * x + 1];
              } else {
                u += data[layout[1].offset + y * layout[1].stride + x];
                v += data[layout[2].offset + y * layout[2].stride + x];
              }
            }
          }
          if (128 - u / 64 > 25 && 128 - v / 64 > 25) n++;
        }
      }
      return n;
    };
    w.itaDecoder = new (w.VideoDecoder)({
      output: (frame: any) => {
        const data = new Uint8Array(frame.allocationSize());
        const index = frame.timestamp;
        const format = frame.format;
        const [width, height] = [frame.codedWidth, frame.codedHeight];
        w.itaFormat = format;
        w.itaPending.push(frame.copyTo(data).then((layout: any) => {
          w.itaFrames.push({ index, green: green(data, layout, format, width, height) });
        }).catch((e: unknown) => w.itaErrors.push(`copyTo: ${String(e)}`)).finally(() => frame.close()));
      },
      error: (e: unknown) => w.itaErrors.push(String(e)),
    });
    w.itaDecoder.configure({ codec, codedWidth: 1280, codedHeight: 720, hardwareAcceleration: 'prefer-software', optimizeForLatency: true });
  }, { codec });
  for (let from = 0; from < units.length; from += 50) {
    const batch = units.slice(from, from + 50).map((u, k) => ({ index: from + k, key: u.nals.includes(5), data: u.data!.toString('base64') }));
    await page.evaluate(async (batch) => {
      const w = window as any;
      for (const { index, key, data } of batch) {
        const bytes = Uint8Array.from(atob(data), (c) => c.charCodeAt(0));
        w.itaDecoder.decode(new (w.EncodedVideoChunk)({ type: key ? 'key' : 'delta', timestamp: index, data: bytes }));
      }
      while (w.itaDecoder.decodeQueueSize > 20) await new Promise((r) => setTimeout(r, 10));
    }, batch);
  }
  return page.evaluate(async () => {
    const w = window as any;
    try {
      await w.itaDecoder.flush();
    } catch (e) {
      w.itaErrors.push(`flush: ${String(e)}`);
    }
    await Promise.all(w.itaPending);
    w.itaDecoder.close();
    return { frames: (w.itaFrames as Decoded[]).sort((a, b) => a.index - b.index), errors: w.itaErrors as string[], format: w.itaFormat as string };
  });
}

/** emcc's FMV window for `ms`: the video's time and its green 16 x 16 blocks (sampled on a canvas) every 100 ms. */
async function watch(page: Page, ms: number): Promise<Sample[]> {
  return page.locator('video.fmv-window-video').evaluate(async (video: HTMLVideoElement, ms) => {
    const canvas = document.createElement('canvas');
    canvas.width = video.videoWidth;
    canvas.height = video.videoHeight;
    const g = canvas.getContext('2d', { willReadFrequently: true })!;
    const samples: { time: number; green: number }[] = [];
    const end = performance.now() + ms;
    while (performance.now() < end) {
      g.drawImage(video, 0, 0);
      const { data, width, height } = g.getImageData(0, 0, canvas.width, canvas.height);
      let n = 0;
      for (let by = 0; by < Math.floor(height / 16); by++) {
        for (let bx = 0; bx < Math.floor(width / 16); bx++) {
          let [r, gr, b] = [0, 0, 0];
          for (const [dx, dy] of [[4, 4], [11, 4], [4, 11], [11, 11]]) {
            const i = ((by * 16 + dy) * width + bx * 16 + dx) * 4;
            r += data[i];
            gr += data[i + 1];
            b += data[i + 2];
          }
          if (gr - r > 4 * 40 && gr - b > 4 * 40) n++;
        }
      }
      samples.push({ time: video.currentTime, green: n });
      await new Promise((resolve) => setTimeout(resolve, 100));
    }
    return samples;
  }, ms);
}

/** The runs of pictures in a row with green blocks: their first and last index. */
function spans(frames: Decoded[]): Array<{ first: number; last: number }> {
  const found: Array<{ first: number; last: number }> = [];
  for (const f of frames) {
    if (f.green === 0) continue;
    const open = found.at(-1);
    if (open !== undefined && open.last === f.index - 1) open.last = f.index;
    else found.push({ first: f.index, last: f.index });
  }
  return found;
}

function bitErrorCounters(monitor: State): { events: number; blocks: number } {
  const text = JSON.stringify((monitor.plugins as State[]).find((p) => p.id === 'fmv'));
  const n = (name: string) => Number(new RegExp(`${name} (\\d+)`).exec(text)?.[1] ?? 0);
  return { events: n('bit error events'), blocks: n('bit error blocks') };
}

let browser: Browser | null = null;
let skipReason: string | null = null;

test.beforeAll(async () => {
  if (FFMPEG === undefined || !existsSync(FFMPEG)) skipReason = `set EMC2_FMV_FFMPEG to an ffmpeg with h264_mf (the MCA's build in tools/ffmpeg); now ${FFMPEG ?? 'unset'}`;
  else if (DTED === '' || !existsSync(join(DTED, 'e017', 'n62.dt2'))) skipReason = `${externalMissing('the Sundsvall DTED', DTED)} (the ESA's external/terrain; or set EMC2_TERRAIN_DTED)`;
  else {
    browser = await installedBrowser();
    if (browser === null) skipReason = 'neither an installed Edge nor Chrome (Playwright channels msedge, chrome)';
  }
});

test.afterAll(async () => {
  await browser?.close();
});

test('T4: with an output link\'s bit errors on, the stream stays healthy (transport stream, H.264 and every ST 0601 set intact) while its pictures carry damaged blocks from an event until the next keyframe, in a third-party decoder and in emcc\'s FMV window, which plays on (F5, AFV; fmv criterion 46)', async ({}, testInfo) => {
  test.skip(skipReason !== null, skipReason ?? '');
  await withM0(testInfo, browser!, async ({ server, open }) => {
    const live = await LiveClient.open(server.baseUrl);
    await live.subscribe({ workspaces: ['*'] });
    const imagery = testInfo.outputPath('imagery');
    makeImagery(imagery);
    const [outPort, inPort] = [await freeUdpPort(), await freeUdpPort()];
    const tap = await startTap(outPort, inPort);
    try {
      await terrainGround(server, DTED); // fmv's ground from terrain (M12 F2)
      const values = await fmvSettings(server, (v) => ({
        ...v,
        imageryFolder: imagery,
        links: [
          { name: OUT_LINK, direction: 'out', mode: 'udp', address: '127.0.0.1', port: outPort, keyframeSeconds: KEYFRAME_SECONDS, bitErrors: BIT_ERRORS },
          { name: IN_LINK, direction: 'in', mode: 'udp', port: inPort },
        ],
      }));
      const outLink = (values.links as State[]).find((l) => l.name === OUT_LINK)!;
      expect(outLink, 'the output link as stored').toMatchObject({ keyframeSeconds: KEYFRAME_SECONDS, bitErrors: BIT_ERRORS });
      const { cameraId, camera } = await flyCamera(server, live, outLink.id, FLIGHT);
      await expect.poll(() => tap.sets.length, { timeout: 60_000, message: `ST 0601 sets at the receiver (${tap.datagrams} datagrams so far)` }).toBeGreaterThan(25);
      expect((await camera()).outputState, 'the camera\'s output link').toBe('ready');

      // emcc's FMV window on the input link.
      const page = await open();
      const panel = page.getByRole('region', { name: 'FMV', exact: true }).last();
      const row = panel.getByRole('listbox', { name: 'FMV streams' }).getByRole('option').filter({ hasText: IN_LINK });
      await expect(row, 'the input link\'s row').toHaveAccessibleName(/H\.264 · 1280 × 720 · .*Live.*Watch$/, { timeout: 30_000 });
      const stream = ((await json(server, 'GET', '/api/plugins/fmv/streams')) as State[]).find((s) => s.name === IN_LINK)!;
      const playerErrors: string[] = [];
      page.on('console', (m) => { if (m.type() === 'error') playerErrors.push(m.text()); });
      page.on('pageerror', (e) => playerErrors.push(`uncaught ${e.message}`));
      await row.getByRole('button', { name: 'Watch' }).click();
      await expect(page.getByRole('dialog', { name: stream.title })).toBeVisible();
      await expect.poll(() => page.locator('video.fmv-window-video').evaluate((v: HTMLVideoElement) => v.videoWidth), { timeout: 15_000, message: 'the video has its size' }).toBe(1280);

      // Record at the receiver while the window plays.
      const countersBefore = bitErrorCounters(await json(server, 'GET', '/api/monitor'));
      const unitsFrom = tap.units.length;
      const setsFrom = tap.sets.length;
      const gapsBefore = tap.continuityGaps;
      const [patsFrom, pmtsFrom] = [tap.pats, tap.pmts];
      tap.record(true);
      const watchFrom = Date.now();
      const samples = await watch(page, WATCH_MS);
      tap.record(false);
      await page.screenshot({ path: testInfo.outputPath('fmv-window.png') });
      const monitor = await json(server, 'GET', '/api/monitor');
      const countersAfter = bitErrorCounters(monitor);
      const fmvEntry = (monitor.plugins as State[]).find((p) => p.id === 'fmv')!;
      testInfo.annotations.push({ type: 'fmv in the Monitor, after recording', description: JSON.stringify({ state: fmvEntry.state, detail: fmvEntry.detail, compute: fmvEntry.compute, conversions: fmvEntry.conversions }) });
      const recorded = tap.units.slice(unitsFrom).filter((u) => u.data !== null);
      const sets = tap.sets.slice(setsFrom, setsFrom + recorded.length);

      // The receiver: a healthy stream.
      const idr = recorded.map((u, i) => (u.nals.includes(5) ? i : -1)).filter((i) => i >= 0);
      const steps = recorded.slice(1).map((u, i) => (u.pts ?? 0) - (recorded[i].pts ?? 0));
      testInfo.annotations.push({ type: 'the receiver, while recording', description: `${recorded.length} access units, ${idr.length} IDR, PTS steps ${Math.min(...steps)} to ${Math.max(...steps)} ticks; ${sets.length} ST 0601 sets; PAT ${tap.pats - patsFrom}, PMT ${tap.pmts - pmtsFrom}; ${tap.continuityGaps - gapsBefore} continuity gaps; ${tap.badPes} bad PES headers` });
      expect(recorded.length, '25 pictures a second, give or take the renderer\'s load').toBeGreaterThan((WATCH_MS / 1000) * 25 * 0.6);
      expect(tap.badDatagrams.slice(0, 5), 'every datagram 7 x 188 bytes of packets').toEqual([]);
      expect(tap.continuityGaps, 'no continuity gap').toBe(0);
      expect(tap.badPes, 'every PES header whole').toBe(0);
      expect(recorded.filter((u) => u.pts === null).length, 'every access unit with a PTS').toBe(0);
      expect(steps.filter((s) => s <= 0 || s > 90_000), 'PTS rising, from the poses\' frame times (40 ms apart; late pictures skipped under load, 0.3 s seen), never by more than 1 s (the mass test\'s stall)').toEqual([]);
      expect(recorded.filter((u) => u.rai !== u.nals.includes(5)).length, 'the random access indicator on the IDR pictures and no other').toBe(0);
      expect(recorded.filter((u) => u.nals.includes(5) && !(u.nals.includes(7) && u.nals.includes(8))).length, 'each IDR picture with its SPS and PPS').toBe(0);
      const idrSteps = idr.slice(1).map((i, k) => (recorded[i].pts! - recorded[idr[k]].pts!) / 90_000);
      testInfo.annotations.push({ type: 'the keyframes', description: `pictures between IDRs ${idr.slice(1).map((i, k) => i - idr[k]).join(' ')}; seconds ${idrSteps.map((s) => s.toFixed(2)).join(' ')}` });
      // ECore's encoder forces a keyframe each keyframeSeconds of its input's time, which counts pictures at the
      // camera's 25 a second (fmv's bit errors predict them so); the PTS, the poses' times, stretch with late pictures.
      expect.soft(idr.slice(1).map((i, k) => i - idr[k]).filter((n) => n !== 25 * KEYFRAME_SECONDS), `a keyframe every ${25 * KEYFRAME_SECONDS} pictures (${KEYFRAME_SECONDS} s at 25 a second)`).toEqual([]);
      expect(tap.pats - patsFrom, 'PAT before every third picture').toBeGreaterThanOrEqual(Math.floor(recorded.length / 3) - 1);
      expect(tap.pmts - pmtsFrom, 'PMT before every third picture').toBeGreaterThanOrEqual(Math.floor(recorded.length / 3) - 1);
      expect(tap.sets.filter((s) => !s.checksumOk).length, 'every ST 0601 checksum right').toBe(0);
      expect(sets.length, 'an ST 0601 set per picture').toBeGreaterThanOrEqual(recorded.length - 5);

      // A third-party player: the browser's own decoder from the first keyframe of the recording.
      const units = recorded.slice(idr[0]);
      const decoderPage = await browser!.newPage();
      await decoderPage.goto(`${server.baseUrl}/api/health`);
      const { frames, errors, format } = await decode(decoderPage, units, codecOf(units[0]));
      await decoderPage.close();
      const keyframes = new Set(units.map((u, i) => (u.nals.includes(5) ? i : -1)).filter((i) => i >= 0));
      const damaged = spans(frames);
      testInfo.annotations.push({ type: 'the third-party decoder', description: `${frames.length} of ${units.length} pictures (${format}), ${errors.length} errors; green spans (first-last, 25 a second) ${damaged.map((s) => `${s.first}-${s.last}`).join(' ')}; keyframes ${[...keyframes].join(' ')}` });
      expect(errors, 'the decoder reports no error').toEqual([]);
      expect(frames.map((f) => f.index), 'a picture for every access unit, in order').toEqual(units.map((_, i) => i));
      expect(damaged.length, 'green blocks at two events at least').toBeGreaterThanOrEqual(2);
      for (const s of damaged) {
        expect.soft(keyframes.has(s.first), `the damage at ${s.first} begins on a picture that is not a keyframe`).toBe(false);
        if (s.last + 1 < units.length) expect.soft(keyframes.has(s.last + 1), `the damage from ${s.first} lasts until the next keyframe (it ends at ${s.last})`).toBe(true);
      }
      expect.soft(frames.filter((f) => keyframes.has(f.index) && f.green > 0).map((f) => f.index), 'every keyframe clean').toEqual([]);
      const starts = damaged.map((s) => units[s.first].pts! / 90_000);
      expect(starts.slice(1).map((t, k) => t - starts[k]).filter((s) => s < BIT_ERRORS.every - BIT_ERRORS.jitter - 0.1), `the events ${BIT_ERRORS.every} ± ${BIT_ERRORS.jitter} s of picture time apart`).toEqual([]);

      // emcc's own player: plays on, damaged at times, clean at others.
      const greenSamples = samples.filter((s) => s.green > 0).length;
      testInfo.annotations.push({ type: 'emcc\'s FMV window, 30 s', description: `video time ${samples[0].time.toFixed(1)} -> ${samples.at(-1)!.time.toFixed(1)} s, ${samples.length} samples, ${greenSamples} with green blocks (most ${Math.max(...samples.map((s) => s.green))})` });
      expect(samples.at(-1)!.time - samples[0].time, 'the video plays on').toBeGreaterThan((WATCH_MS / 1000) * 0.9);
      expect(playerErrors, 'no player error').toEqual([]);
      expect(greenSamples, 'the window shows green blocks at an event').toBeGreaterThan(0);
      expect(samples.length - greenSamples, 'and a clean picture again').toBeGreaterThan(samples.length / 4);

      // The KLV drives the input link's camera on.
      const cameras = latest(live, 'fmv.camera', IN_SOURCE);
      expect(cameras.size, 'one camera from the input link').toBe(1);
      const [symbolId] = [...cameras.keys()];
      const path = states(live, symbolId).filter((m) => m.t >= watchFrom);
      const [{ metres: moved }] = inverse([[path[0].at, path.at(-1)!.at]]);
      testInfo.annotations.push({ type: 'the camera symbol while recording', description: `${path.length} states, moved ${Math.round(moved)} m` });
      expect(moved, 'the camera symbol moves with the track (60 m/s)').toBeGreaterThan(1_000);

      // fmv's Monitor entry counts the events.
      testInfo.annotations.push({ type: 'fmv\'s counters', description: `${JSON.stringify(countersBefore)} -> ${JSON.stringify(countersAfter)}` });
      expect(countersAfter.events - countersBefore.events, 'the events counted').toBeGreaterThanOrEqual(damaged.length - 1);
      expect(countersAfter.blocks, 'the blocks counted').toBeGreaterThan(countersBefore.blocks);

      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/stop`, {});
    } finally {
      // The annotations in the run's output too, for the report.
      for (const a of testInfo.annotations) console.log(`${a.type}: ${a.description}`);
      await tap.close();
      await live.close();
    }
  }, { serverArgs: [`--emc2.conversions.ffmpeg=${FFMPEG}`] });
});
