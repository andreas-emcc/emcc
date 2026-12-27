import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { HEIGHTS, HEIGHTS_MAX_POSITIONS, MAP_VIEW, type HeightService } from '@emc2/plugin-sdk';
import { createFakeContext, createFakeMapView, createFakeUser } from '@emc2/plugin-sdk/testing';
import manifest from '../../plugin.json' with { type: 'json' };
import plugin from '../src/index.tsx';

// `emc2.heights` from the web part (M12, the brief's function 18, criterion 43): positions go to `GET heights` in longitude, latitude order.

type Answer = { status: number; body: unknown };
let answer: Answer;
const fetchMock = vi.fn<typeof fetch>(() => Promise.resolve(new Response(JSON.stringify(answer.body), { status: answer.status })));

beforeEach(() => {
  answer = { status: 200, body: { heights: [1177.6, null] } };
  fetchMock.mockClear();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

function settingDefaults(): Record<string, never> {
  return Object.fromEntries(Object.entries(manifest.settings.properties).map(([name, schema]) => [name, schema.default])) as Record<string, never>;
}

async function activated(options: Partial<Parameters<typeof createFakeContext>[0]> = {}) {
  const ctx = createFakeContext({ pluginId: manifest.id, settings: settingDefaults(), uses: manifest.uses, provides: manifest.provides, ...options });
  ctx.provideAs(MAP_VIEW, createFakeMapView({ pluginId: manifest.id }));
  await plugin.activate(ctx);
  await new Promise((resolve) => setTimeout(resolve, 0)); // the panel's own first call, for the status, has been made
  fetchMock.mockClear();
  return ctx;
}

/** The `at` of the one request made, decoded. */
function at(): string {
  expect(fetchMock).toHaveBeenCalledTimes(1);
  const target = fetchMock.mock.calls[0]?.[0];
  const url = new URL(typeof target === 'string' ? target : '', 'http://emc2.test/');
  expect(url.pathname.endsWith('/heights')).toBe(true);
  return url.searchParams.get('at') ?? '';
}

describe('emc2.heights in the web part (function 18, criterion 43)', () => {
  it('declares the service it provides in the manifest', () => {
    expect(manifest.provides).toEqual(['emc2.heights']);
    expect(manifest.sdkVersion).toBe('^1.14.0');
  });

  it('provides HEIGHTS after activation, also to a user who may not use the tools (a login is all the endpoint needs)', async () => {
    const ctx = await activated({ user: createFakeUser({ permissions: [] }) });
    const heights = await ctx.services.get(HEIGHTS);
    expect(typeof heights.heightAt).toBe('function');
    expect(ctx.addedPanels).toHaveLength(0);
  });

  it('is not provided from a window page, where only the window shows', async () => {
    const ctx = await activated({ windowPage: { viewId: 'w', key: 'w', params: {} } });
    // nothing provides the key: the fake's `get` waits for a provider, which a window page never has
    let got: HeightService | null = null;
    void ctx.services.get(HEIGHTS).then((h) => {
      got = h;
    });
    await Promise.resolve();
    expect(got).toBeNull();
  });

  it('heightAt of two positions makes one GET with at in longitude, latitude order, and resolves the list in order', async () => {
    const ctx = await activated();
    const heights = await ctx.services.get(HEIGHTS);
    // latitude differs from longitude, and the third number is ignored
    const got = await heights.heightAt([
      [17.31, 62.39, 55],
      [17.32, 62.4],
    ]);
    expect(got).toEqual([1177.6, null]);
    expect(at()).toBe('17.31,62.39;17.32,62.4');
  });

  it('writes tiny and whole numbers as plain decimals the server reads, never an exponent', async () => {
    const ctx = await activated();
    const heights = await ctx.services.get(HEIGHTS);
    answer = { status: 200, body: { heights: [1, 2, 3] } };
    await heights.heightAt([
      [1e-7, -0],
      [-179.123456789012, 100 / 3],
      [180, -90],
    ]);
    expect(at()).toBe('0.0000001,0;-179.123456789,33.333333333;180,-90');
  });

  it('rejects none and 65 positions without a request, and takes 64', async () => {
    const ctx = await activated();
    const heights = await ctx.services.get(HEIGHTS);
    await expect(heights.heightAt([])).rejects.toThrow(Error);
    await expect(heights.heightAt(Array.from({ length: HEIGHTS_MAX_POSITIONS + 1 }, (): [number, number] => [17.3, 62.4]))).rejects.toThrow('1 to 64 positions, not 65');
    expect(fetchMock).not.toHaveBeenCalled();
    answer = { status: 200, body: { heights: Array.from({ length: 64 }, () => 7) } };
    expect(await heights.heightAt(Array.from({ length: 64 }, (): [number, number] => [17.3, 62.4]))).toHaveLength(64);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('rejects a position that is not a longitude and a latitude without a request', async () => {
    const ctx = await activated();
    const heights = await ctx.services.get(HEIGHTS);
    await expect(heights.heightAt([[62.4, 95]])).rejects.toThrow('position 1');
    await expect(heights.heightAt([[17.3, 62.4], [Number.NaN, 1]])).rejects.toThrow('position 2');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('rejects an answer but 200 with the status and the reason', async () => {
    const ctx = await activated();
    const heights = await ctx.services.get(HEIGHTS);
    answer = { status: 503, body: { error: 'the heights took longer than the time they are given' } };
    const error: unknown = await heights.heightAt([[17.3, 62.4]]).catch((e: unknown) => e);
    expect(error).toBeInstanceOf(Error);
    expect((error as Error).message).toContain('503');
    expect((error as Error).message).toContain('the heights took longer than the time they are given');
    expect((error as { status?: number }).status).toBe(503);
    // a 409 and one without a body
    answer = { status: 409, body: { error: 'a heights request is already running for you' } };
    await expect(heights.heightAt([[17.3, 62.4]])).rejects.toThrow('409');
    fetchMock.mockImplementationOnce(() => Promise.resolve(new Response('', { status: 502 })));
    await expect(heights.heightAt([[17.3, 62.4]])).rejects.toThrow('502');
  });

  it('rejects an answer that has not one height for each position', async () => {
    const ctx = await activated();
    const heights = await ctx.services.get(HEIGHTS);
    answer = { status: 200, body: { heights: [1] } };
    await expect(heights.heightAt([[17.3, 62.4], [17.4, 62.5]])).rejects.toThrow('not one height for each position');
    answer = { status: 200, body: { heights: ['high'] } };
    await expect(heights.heightAt([[17.3, 62.4]])).rejects.toThrow('height');
  });

  it('says so when the server cannot be reached', async () => {
    const ctx = await activated();
    const heights = await ctx.services.get(HEIGHTS);
    fetchMock.mockImplementationOnce(() => Promise.reject(new TypeError('network down')));
    await expect(heights.heightAt([[17.3, 62.4]])).rejects.toThrow('cannot be reached');
  });
});
