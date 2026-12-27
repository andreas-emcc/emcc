// Quick run: @plugin-fmv @plugin-uav-simulation @streams
// Quick run of this file alone (needs an ffmpeg with h264_mf, the ESA's Sundsvall DTED and an installed Edge or Chrome):
//   $env:EMC2_FMV_FFMPEG = '<an ffmpeg.exe, e.g. tools\ffmpeg\out\ffmpeg.exe of a checkout that built it>'
//   $env:EMC2_EXTERNAL_ROOT = '<the ESA's external services folder>'   (or EMC2_TERRAIN_DTED = '<a DTED folder>')
//   node tests/integration/run.mjs --skip-build -- specs/external/fmv-model-softness.spec.ts
import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test, type Browser, type Page } from '@playwright/test';
import { externalMissing, externalPath } from '../../lib/external.mjs';
import { createLayer, createSymbol, LiveClient } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';
import type { OwnServer } from '../../lib/own-server';
import { freeUdpPort } from '../../lib/udp-peer.mjs';
import { fmvSettings, installedBrowser, json, startTap, type AccessUnit, type State, type Tap, terrainGround } from '../../lib/uav';

// M10 RC3, the models' softness per camera (owner AKT A, ALA; ADR-0067 point 5; uav-simulation's function 25 and fmv's
// functions 39 and 41): a uav-simulation camera in Track an object mode, 4° wide, on a slow simulator platform at
// 300 m over the sea east of Sundsvall (the ESA's DTED is 0 m there, and no imagery is set, so the ground is flat), with
// "Show the simulated tracks as 3D models" on and a simulated tank as its target, sends to an fmv output link; the
// test's receiver on loopback records the H.264, and the browser's own decoder (WebCodecs) decodes it. The camera's
// modelSoftness is changed while it runs (POST /cameras/{id}): Off, then Strong, then Off again, then the models off as a
// control. Checked:
// - the camera's settings name each value, and the camera, its output link and the stream run on through the changes
//   (no restart: no continuity gap, the PTS rising by at most 1 s, the camera running throughout);
// - the model's edge is softer at Strong: the sharpest luma step between neighbouring pixels in the frame's middle (where
//   the tracked tank is drawn), the median over the recorded pictures, is clearly lower at Strong than at Off, and the
//   second Off is as sharp as the first again; with the models off the middle's sharpest step is lower than Strong's, so
//   the step measured is the model's edge. PCA-fmv's own measure after H.264 was 47 at Off and 16 at Strong.
// Skipped, with the reason, without EMC2_FMV_FFMPEG, the DTED or an installed Edge or Chrome. About 2 minutes.

test.describe.configure({ timeout: 600_000 });

const FFMPEG = process.env.EMC2_FMV_FFMPEG;
const DTED = process.env.EMC2_TERRAIN_DTED ?? externalPath('terrain', 'dted');
const OUT_LINK = 'ITA softness out';
/** The tank: UNCLASSIFIED, over the sea, latitude ≠ longitude. */
const TANK: [number, number] = [17.65, 62.30];
const TANK_SIDC = '10061500001202000000';
/** The platform: about 760 m south-west of the tank, at 300 m, slowly towards it. */
const ROUTE: [number, number][] = [[17.64, 62.295], [17.645, 62.2975]];
const ALTITUDE = 300;
const SPEED = 5;
const FOV = 4;
const RECORD_MS = 5_000;
const SETTLE_MS = 2_000;
/** The middle of the 1280 × 720 frame where the tracked tank is drawn (about 150 px long here). */
const BOX = { x0: 440, x1: 840, y0: 200, y1: 520 };

type Window = { softness: number; models: boolean; pictures: number; steps: number[]; median: number };

function median(values: number[]): number {
  const s = [...values].sort((a, b) => a - b);
  return s.length === 0 ? NaN : s[Math.floor(s.length / 2)];
}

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
 * Decodes the access units with the browser's own H.264 decoder (WebCodecs, in software) in a page of the server's
 * origin, and gives each picture's sharpest luma step between neighbouring pixels (across and down) inside BOX.
 */
async function sharpest(page: Page, units: AccessUnit[]): Promise<{ steps: number[]; errors: string[] }> {
  await page.evaluate(({ codec, box }) => {
    const w = window as any;
    w.itaSteps = [];
    w.itaErrors = [];
    w.itaPending = [];
    w.itaDecoder = new (w.VideoDecoder)({
      output: (frame: any) => {
        const data = new Uint8Array(frame.allocationSize());
        const index = frame.timestamp;
        w.itaPending.push(frame.copyTo(data).then((layout: any) => {
          const { offset, stride } = layout[0]; // the luma plane, in NV12 and I420 alike
          let most = 0;
          for (let y = box.y0; y < box.y1; y++) {
            const row = offset + y * stride;
            for (let x = box.x0; x < box.x1; x++) {
              const v = data[row + x];
              const across = Math.abs(data[row + x + 1] - v);
              const down = Math.abs(data[row + stride + x] - v);
              if (across > most) most = across;
              if (down > most) most = down;
            }
          }
          w.itaSteps.push({ index, most });
        }).catch((e: unknown) => w.itaErrors.push(`copyTo: ${String(e)}`)).finally(() => frame.close()));
      },
      error: (e: unknown) => w.itaErrors.push(String(e)),
    });
    w.itaDecoder.configure({ codec, codedWidth: 1280, codedHeight: 720, hardwareAcceleration: 'prefer-software', optimizeForLatency: true });
  }, { codec: codecOf(units[0]), box: BOX });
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
    const steps = (w.itaSteps as Array<{ index: number; most: number }>).sort((a, b) => a.index - b.index).map((s) => s.most);
    return { steps, errors: w.itaErrors as string[] };
  });
}

async function applied(client: LiveClient, request: { entityType: string; operation: string }): Promise<void> {
  expect(await client.change(request), `${request.entityType} ${request.operation}`).toMatchObject({ outcome: 'applied' });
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

test('a camera\'s model softness reaches fmv\'s pose while the camera runs: Strong draws the tracked model\'s edge visibly softer than Off, and Off is sharp again (M10 RC3; owner AKT A, ALA)', async ({}, testInfo) => {
  test.skip(skipReason !== null, skipReason ?? '');
  await withM0(testInfo, browser!, async ({ server }) => {
    const live = await LiveClient.open(server.baseUrl);
    await live.subscribe({ workspaces: ['*'] });
    const [outPort, nowhere] = [await freeUdpPort(), await freeUdpPort()];
    const tap: Tap = await startTap(outPort, nowhere);
    try {
      await terrainGround(server, DTED); // fmv's ground from terrain (M12 F2)
      const values = await fmvSettings(server, (v) => ({
        ...v,
        links: [{ name: OUT_LINK, direction: 'out', mode: 'udp', address: '127.0.0.1', port: outPort }],
      }));
      const outLink = (values.links as State[]).find((l) => l.name === OUT_LINK)!;
      const { cameraId, camera } = await trackTank(server, live, outLink.id);
      await expect.poll(() => tap.sets.length, { timeout: 60_000, message: `ST 0601 sets at the receiver (${tap.datagrams} datagrams so far)` }).toBeGreaterThan(25);
      expect((await camera()).outputState, 'the camera\'s output link').toBe('ready');

      const decoderPage = await browser!.newPage();
      await decoderPage.goto(`${server.baseUrl}/api/health`);
      const gapsBefore = tap.continuityGaps;
      const windows: Window[] = [];
      let unitsFrom = tap.units.length;
      // Off, Strong, Off, then the models off: the control that the step measured is the model's edge.
      for (const [softness, models] of [[0, true], [3, true], [0, true], [0, false]] as const) {
        await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}`, { modelSoftness: softness, models });
        const now = await camera();
        expect(now.settings.modelSoftness, `the camera's settings name softness ${softness}`).toBe(softness);
        expect(now.settings.models, `the camera's settings name the models ${models ? 'on' : 'off'}`).toBe(models);
        expect(now.state, 'the camera runs on through the change').toBe('running');
        await new Promise((r) => setTimeout(r, SETTLE_MS));
        unitsFrom = tap.units.length;
        tap.record(true);
        await new Promise((r) => setTimeout(r, RECORD_MS));
        tap.record(false);
        const recorded = tap.units.slice(unitsFrom).filter((u) => u.data !== null);
        const first = recorded.findIndex((u) => u.nals.includes(5));
        expect(first, `an IDR picture in the ${RECORD_MS / 1000} s recorded at softness ${softness}`).toBeGreaterThanOrEqual(0);
        const units = recorded.slice(first);
        const { steps, errors } = await sharpest(decoderPage, units);
        expect(errors, 'the decoder reports no error').toEqual([]);
        expect(steps.length, 'a picture for every access unit').toBe(units.length);
        windows.push({ softness, models, pictures: steps.length, steps, median: median(steps) });
        expect((await camera()).state, 'the camera still runs').toBe('running');
      }
      await decoderPage.close();

      // The stream ran on through the changes: nothing restarted.
      const timed = tap.units.filter((u) => u.pts !== null);
      const ptsSteps = timed.slice(1).map((u, i) => u.pts! - timed[i].pts!);
      testInfo.annotations.push({ type: 'the stream', description: `${tap.datagrams} datagrams, ${tap.continuityGaps - gapsBefore} continuity gaps while changing, ${tap.badDatagrams.length} bad datagrams, ${tap.sets.filter((s) => !s.checksumOk).length} ST 0601 checksum faults, largest PTS step ${(Math.max(...ptsSteps) / 90).toFixed(0)} ms after picture ${ptsSteps.indexOf(Math.max(...ptsSteps)) + 1} of ${timed.length}` });
      for (const w of windows) {
        testInfo.annotations.push({ type: w.models ? `softness ${w.softness}` : 'models off', description: `${w.pictures} pictures; sharpest luma step in the frame's middle: median ${w.median}, range ${Math.min(...w.steps)} to ${Math.max(...w.steps)}` });
      }
      expect(tap.continuityGaps - gapsBefore, 'no continuity gap through the changes').toBe(0);
      expect(tap.badDatagrams.slice(0, 5), 'every datagram 7 x 188 bytes of packets').toEqual([]);
      expect(ptsSteps.filter((s) => s <= 0 || s > 90_000), 'the PTS rising, never by more than 1 s').toEqual([]);

      const [off, strong, offAgain, none] = windows;
      expect(off.median, 'a sharp model edge at Off (the frame\'s middle holds the tank)').toBeGreaterThanOrEqual(30);
      expect(strong.median, 'Strong visibly softer than Off: its sharpest step at most 0.7 of Off\'s').toBeLessThanOrEqual(off.median * 0.7);
      expect(off.median - strong.median, 'and at least 10 luma levels lower').toBeGreaterThanOrEqual(10);
      expect(offAgain.median, 'Off again as sharp as the first Off (within 0.8)').toBeGreaterThanOrEqual(off.median * 0.8);
      expect(none.median, "with the models off the frame's middle has no such edge: the step is the model's").toBeLessThan(strong.median);

      await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/stop`, {});
    } finally {
      for (const a of testInfo.annotations) console.log(`${a.type}: ${a.description}`);
      await tap.close();
      await live.close();
    }
  }, { serverArgs: [`--emc2.conversions.ffmpeg=${FFMPEG}`] });
});

/**
 * A simulated tank and a simulator platform in Simulation, and a uav-simulation camera on the platform tracking the
 * tank with the 3D models on, sending to the fmv output link `outLinkId`; all started.
 */
async function trackTank(server: OwnServer, live: LiveClient, outLinkId: string): Promise<{ cameraId: string; camera: () => Promise<State> }> {
  const layer = createLayer('ITA softness', { workspace: 'simulator.simulation' });
  await applied(live, layer);
  const tank = createSymbol(layer.entityId, 0, { name: 'Tank 1' }) as any;
  tank.data.geometry.coordinates = TANK;
  tank.data.symbol = { standard: 'APP-6D', sidc: TANK_SIDC };
  await applied(live, tank);
  const platform = createSymbol(layer.entityId, 1, { name: 'Hawk 1' }) as any;
  platform.data.geometry.coordinates = ROUTE[0];
  platform.data.symbol = { standard: 'APP-6D', sidc: '10030100001101000000' };
  await applied(live, platform);
  const route = createSymbol(layer.entityId, 2, { name: 'ITA softness route' }) as any;
  route.data = {
    type: 'core.shape', dataType: 'simulator.route', dataSource: 'manual', layerId: layer.entityId,
    geometry: { type: 'LineString', coordinates: ROUTE },
    style: { strokeColor: '#2C784C', strokeWidth: 2, strokeDash: 'dash', pointMarkers: 'circle' },
    properties: { name: 'ITA softness route' }, label: route.data.label,
    extensions: { simulator: { points: [{ speedKind: 'instant', speed: SPEED, altitudeKind: 'instant', altitude: ALTITUDE }, {}], groups: [], end: 'stop' } },
  };
  await applied(live, route);
  await json(server, 'POST', '/api/plugins/simulator/put-on-route', { route: route.entityId, kind: 'single', objects: [platform.entityId] });

  await expect.poll(async () => (await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).outputs as State[], { message: 'the output link on offer' })
    .toContainEqual(expect.objectContaining({ id: `fmv/out-${outLinkId}` }));
  const created = await json(server, 'POST', '/api/plugins/uav-simulation/cameras', {
    platform: platform.entityId, mode: 'trackObject', target: tank.entityId, horizontalFov: FOV,
    frameSize: '1280x720', frameRate: 25, mission: 'ITA softness', output: `fmv/out-${outLinkId}`, models: true, modelSoftness: 0,
  });
  const cameraId: string = created.id ?? created.camera?.id;
  expect(cameraId, `the new camera: ${JSON.stringify(created)}`).toEqual(expect.any(String));
  await json(server, 'POST', '/api/plugins/simulator/routes/start', {});
  await json(server, 'POST', `/api/plugins/uav-simulation/cameras/${cameraId}/start`, {});
  const camera = async () => ((await json(server, 'GET', '/api/plugins/uav-simulation/cameras')).cameras as State[]).find((c) => c.id === cameraId)!;
  await expect.poll(async () => (await camera()).state, { timeout: 15_000, message: 'the camera runs' }).toBe('running');
  return { cameraId, camera };
}
