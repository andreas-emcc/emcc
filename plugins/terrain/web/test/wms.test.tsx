import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { MAP_VIEW, type JsonValue } from '@emc2/plugin-sdk';
import { createFakeContext, createFakeMapView, createFakeUser } from '@emc2/plugin-sdk/testing';
import manifest from '../../plugin.json' with { type: 'json' };
import plugin from '../src/index.tsx';
import type { WmsSource } from '../src/WmsFields.tsx';

// The WMS heights' drawn field and the panel's words for it (M12, the brief's functions 14, 16 and 17, criterion 38's first part).

const URL = 'https://wms.example/ows';
const NO_CAPS: WmsSource = {
  url: URL,
  enabled: true,
  capabilities: null,
  capabilitiesReason: null,
  tiles: { count: 41, bytes: 12_897_484, fetched: 7, limitMegabytes: 512, notKeeping: null },
  reason: { text: 'connection refused', since: '2026-12-12T17:46:04Z' },
  line: 'WMS heights: not fetching from wms.example (connection refused, since 2026-12-12T17:46:04Z)',
  checkByteOrder: false,
};
const CAPS: WmsSource = {
  ...NO_CAPS,
  reason: null,
  capabilities: {
    url: URL,
    at: '2026-12-12T18:00:00Z',
    layers: [
      { name: 'roads', title: 'Roads', crs: ['EPSG:3857'], usable: false },
      { name: 'emc2:terrain-sundsvall', title: 'Terrain Sundsvall', crs: ['EPSG:4326', 'EPSG:3006'], usable: true },
    ],
    formats: ['image/png', 'application/bil32'],
  },
};

let answers: { get: WmsSource; post: WmsSource };
const fetchMock = vi.fn((_url: string, init?: RequestInit) =>
  Promise.resolve(new Response(JSON.stringify(init?.method === 'POST' ? answers.post : answers.get), { status: 200 })),
);

beforeEach(() => {
  answers = { get: NO_CAPS, post: CAPS };
  fetchMock.mockClear();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function settingDefaults(): Record<string, JsonValue> {
  return Object.fromEntries(Object.entries(manifest.settings.properties).map(([name, schema]) => [name, schema.default]));
}

async function activated(permissions?: readonly string[]) {
  const ctx = createFakeContext({
    pluginId: manifest.id,
    settings: settingDefaults(),
    uses: manifest.uses,
    ...(permissions === undefined ? {} : { user: createFakeUser({ permissions }) }),
  });
  ctx.provideAs(MAP_VIEW, createFakeMapView({ pluginId: manifest.id }));
  await plugin.activate(ctx);
  return ctx;
}

async function field(ctx: Awaited<ReturnType<typeof activated>>, value: JsonValue | undefined, siblings: Record<string, JsonValue>) {
  const Component = ctx.settingsFields.get('wms-layer')?.component;
  if (Component === undefined) throw new Error('no field wms-layer');
  const view = render(<Component {...ctx.settingsFieldProps('wms-layer', { ...(value === undefined ? {} : { value }), siblings })} />);
  await act(() => Promise.resolve());
  return view;
}

describe('the WMS heights settings (function 17)', () => {
  it('has the drawn field the manifest marks, also for an admin who may not use the tools', async () => {
    const marked = manifest.settings.properties.wms.properties.layer['x-emc2'].field;
    expect(marked).toBe('wms-layer');
    expect([...(await activated()).settingsFields.keys()]).toEqual([marked]);
    expect([...(await activated([])).settingsFields.keys()]).toEqual([marked]);
  });

  it('declares the wms group folded, off by default, with crsCodes and no token in the defaults', () => {
    const wms = manifest.settings.properties.wms;
    expect(wms.default.enabled).toBe(false);
    expect(wms.default.crsCodes).toEqual(['EPSG:4326', 'EPSG:3006']);
    expect(Object.keys(wms.default)).not.toContain('token');
    expect(wms.properties.crsCodes.maxItems).toBe(8);
    expect(wms.properties.metresPerPost.minimum).toBe(1);
    expect(wms.properties.metresPerPost.maximum).toBe(1000);
    expect(wms.properties.requestsAtOnce.maximum).toBe(8);
    expect(wms.properties.timeoutSeconds.maximum).toBe(20);
    expect(wms.properties.cacheMegabytes.minimum).toBe(10);
    expect(manifest.internet.hosts).toEqual([]);
    expect(manifest.sdkVersion).toBe('^1.14.0');
  });

  it('wms-layer: before Get layers the value as text, the kept tiles and the reason; then the layers, the usable ones first', async () => {
    const ctx = await activated();
    await field(ctx, 'emc2:terrain-sundsvall', { url: URL });
    expect(fetchMock).toHaveBeenCalledWith(`${ctx.serverBase}wms/source`);
    expect(screen.getByLabelText<HTMLInputElement>('Layer').value).toBe('emc2:terrain-sundsvall');
    expect(screen.getByText('12.3 MB of 512 MB kept (41 tiles), 7 fetched since start')).toBeDefined();
    expect(screen.getByText('The WMS does not work: connection refused (since 2026-12-12 17:46:04 UTC)')).toBeDefined();
    fireEvent.click(screen.getByRole('button', { name: 'Get layers' }));
    await act(() => Promise.resolve());
    const options = [...screen.getByLabelText<HTMLSelectElement>('Layer').options].map((o) => o.textContent);
    expect(options).toEqual(['Terrain Sundsvall (emc2:terrain-sundsvall)', 'Roads (roads) — no usable CRS']);
    expect(fetchMock).toHaveBeenCalledWith(`${ctx.serverBase}wms/capabilities`, expect.objectContaining({ method: 'POST' }));
  });

  it('wms-layer: a new address that is not saved says that Get layers asks the saved one', async () => {
    const ctx = await activated();
    await field(ctx, '', { url: 'https://other.example/ows' });
    expect(screen.getByText('Get layers asks the saved server: save the new address first.')).toBeDefined();
  });

  it('wms-layer: a tile in the wrong byte order is said, and the drive being full', async () => {
    answers = { get: { ...NO_CAPS, reason: null, checkByteOrder: true, tiles: { ...NO_CAPS.tiles, notKeeping: 'the drive is nearly full' } }, post: CAPS };
    const ctx = await activated();
    await field(ctx, 'x', { url: URL });
    expect(screen.getByText('The tiles look wrong: check the byte order.')).toBeDefined();
    expect(screen.getByText(/not keeping tiles \(the drive is nearly full\)/)).toBeDefined();
  });
});

describe('the panel names the WMS (functions 16 and 17)', () => {
  const heightMapAnswer = {
    bands: [{ index: 0, lowest: 100, highest: 200, areas: [] }],
    highest: { position: [17.3, 62.4], height: 199 },
    lowest: 100,
    level: null,
    source: 'WMS 10 m',
    spacing: 10,
    cells: 0,
    wmsTiles: 4,
    partlyWithoutWmsHeights: true,
    heightCells: 1000,
    simplified: 0,
    leftOut: 0,
    positions: 1,
    partlyWithoutData: false,
    partlyFromCoarser: true,
    millis: 20,
    notes: [],
  };

  async function mounted(status: unknown) {
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) => {
        const path = url.slice(url.lastIndexOf('/') + 1);
        if (path === 'status') return Promise.resolve(new Response(JSON.stringify(status), { status: 200 }));
        if (path === 'heightmap') return Promise.resolve(new Response(JSON.stringify(heightMapAnswer), { status: 200 }));
        return Promise.resolve(new Response('{}', { status: 200 }));
      }),
    );
    const ctx = createFakeContext({ pluginId: manifest.id, settings: settingDefaults(), uses: manifest.uses });
    const map = createFakeMapView({ pluginId: manifest.id });
    ctx.provideAs(MAP_VIEW, map);
    await plugin.activate(ctx);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    return { ctx, map };
  }

  it('names the local sources beside the WMS tiles: the next source where a tile is missing', async () => {
    const answer = { ...heightMapAnswer, cells: 1, partlyWithoutWmsHeights: false };
    vi.stubGlobal(
      'fetch',
      vi.fn((url: string) => {
        const path = url.slice(url.lastIndexOf('/') + 1);
        const body = path === 'status' ? { state: 'ready', cells: 2, geoTiffFiles: 0 } : path === 'heightmap' ? answer : {};
        return Promise.resolve(new Response(JSON.stringify(body), { status: 200 }));
      }),
    );
    const ctx = createFakeContext({ pluginId: manifest.id, settings: settingDefaults(), uses: manifest.uses });
    const map = createFakeMapView({ pluginId: manifest.id });
    ctx.provideAs(MAP_VIEW, map);
    await plugin.activate(ctx);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    fireEvent.click(screen.getByRole('button', { name: 'Draw a circle' }));
    await waitFor(() => {
      expect(map.runningInteraction).toBe('draw:circle');
    });
    await act(async () => {
      map.completeDrawing({ type: 'Circle', center: [17.3, 62.4], radius: 500 });
      await Promise.resolve();
    });
    const result = await screen.findByLabelText('Height map result');
    expect(result.textContent).toContain('WMS 10 m, 4 tiles read, 1 local source read');
  });

  it('a folder with no cell and no file is not empty while the WMS is on or has kept tiles', async () => {
    await mounted({ state: 'ready', cells: 0, geoTiffFiles: 0, wms: { enabled: true, tiles: 0 } });
    await waitFor(() => {
      expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Pick the observer' }).disabled).toBe(false);
    });
    expect(screen.queryByText(/holds no usable height data/)).toBeNull();
    cleanup();
    await mounted({ state: 'ready', cells: 0, geoTiffFiles: 0, wms: { enabled: false, tiles: 12 } });
    await waitFor(() => {
      expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Pick the observer' }).disabled).toBe(false);
    });
    cleanup();
    await mounted({ state: 'ready', cells: 0, geoTiffFiles: 0, wms: { enabled: false, tiles: 0 } });
    expect((await screen.findAllByText(/holds no usable height data/)).length).toBeGreaterThan(0);
  });
});
