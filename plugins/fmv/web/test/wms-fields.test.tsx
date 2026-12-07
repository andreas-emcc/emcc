import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { JsonValue } from '@emc2/plugin-sdk';
import { createFakeContext } from '@emc2/plugin-sdk/testing';
import manifest from '../../plugin.json' with { type: 'json' };
import plugin from '../src/index.tsx';
import type { WmsSource } from '../src/WmsFields.tsx';

// The WMS source's drawn fields (M10 F9, brief section 11 function 36, criterion 53).

const URL = 'https://wms.example/ows';
const NO_CAPS: WmsSource = {
  url: URL,
  capabilities: null,
  capabilitiesReason: null,
  tiles: { kept: 11, bytes: 2_097_152, fetched: 7 },
  reason: { text: 'unknown layer ortho_2024', since: '2026-11-24T17:46:04Z' },
};
const CAPS: WmsSource = {
  ...NO_CAPS,
  reason: null,
  capabilities: {
    url: URL,
    at: '2026-11-24T18:00:00Z',
    layers: [
      { name: 'roads', title: 'Roads', crs: ['EPSG:4326'] },
      { name: 'ortho', title: 'Orthophoto', crs: ['EPSG:4326', 'epsg:3006'] }, // in lower case, as some servers write it
    ],
    formats: ['image/png', 'image/tiff'],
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

async function activated() {
  const ctx = createFakeContext({ pluginId: manifest.id });
  await plugin.activate(ctx);
  return ctx;
}

async function field(ctx: Awaited<ReturnType<typeof activated>>, name: string, value: JsonValue | undefined, siblings: Record<string, JsonValue>) {
  const Component = ctx.settingsFields.get(name)?.component;
  if (Component === undefined) throw new Error(`no field ${name}`);
  const view = render(<Component {...ctx.settingsFieldProps(name, { ...(value === undefined ? {} : { value }), siblings })} />);
  await act(() => Promise.resolve());
  return view;
}

const options = (label: string) =>
  [...screen.getByLabelText<HTMLSelectElement>(label).options].map((o) => ({ value: o.value, label: o.textContent, disabled: o.disabled }));

describe('the drawn fields (criterion 53)', () => {
  it('are registered for the names the manifest marks, and only those', async () => {
    const ctx = await activated();
    const wms = manifest.settings.properties.wms.properties;
    const marked = [wms.layer['x-emc2'].field, wms.format['x-emc2'].field];
    expect([...ctx.settingsFields.keys()].sort()).toEqual([...marked].sort());
  });

  it('wms-layer: before Get layers the value as text, the tile count and the reason; then the layers, those in the CRS first', async () => {
    const ctx = await activated();
    await field(ctx, 'wms-layer', 'ortho_2024', { url: URL, crs: 'EPSG:3006' });
    expect(fetchMock).toHaveBeenCalledWith(`${ctx.serverBase}wms/source`);
    expect(screen.getByLabelText<HTMLInputElement>('Layer').value).toBe('ortho_2024');
    expect(screen.getByText('11 tiles kept (2.0 MB), 7 fetched since start')).toBeDefined();
    expect(screen.getByText('The WMS does not work: unknown layer ortho_2024 (since 2026-11-24 17:46:04 UTC)')).toBeDefined();

    fireEvent.click(screen.getByRole('button', { name: 'Get layers' }));
    await act(() => Promise.resolve());
    await act(() => Promise.resolve());
    expect(fetchMock).toHaveBeenCalledWith(`${ctx.serverBase}wms/capabilities`, expect.objectContaining({ method: 'POST' }));
    expect(options('Layer')).toEqual([
      { value: 'ortho_2024', label: "ortho_2024 — not in the server's list", disabled: false },
      { value: 'ortho', label: 'Orthophoto (ortho)', disabled: false },
      { value: 'roads', label: 'Roads (roads) — not in EPSG:3006', disabled: false },
    ]);
    fireEvent.change(screen.getByLabelText('Layer'), { target: { value: 'ortho' } });
    expect(ctx.settingsFieldChanges).toEqual([{ name: 'wms-layer', value: 'ortho' }]);
  });

  it('wms-layer: reads the source each time it shows and every 5 s while shown, so the count and the reason stay current', async () => {
    vi.useFakeTimers();
    try {
      const ctx = await activated();
      const view = await field(ctx, 'wms-layer', 'ortho', { url: URL });
      const sourceReads = () => fetchMock.mock.calls.filter(([u]) => u === `${ctx.serverBase}wms/source`).length;
      expect(sourceReads()).toBe(1);
      answers.get = { ...NO_CAPS, reason: { text: 'server not reached', since: '2026-11-24T18:00:00Z' } };
      await act(() => vi.advanceTimersByTimeAsync(5000));
      expect(sourceReads()).toBe(2);
      expect(screen.getByText('The WMS does not work: server not reached (since 2026-11-24 18:00:00 UTC)')).toBeDefined();
      view.unmount();
      await act(() => vi.advanceTimersByTimeAsync(10_000));
      expect(sourceReads()).toBe(2); // not while it is not shown
      await field(ctx, 'wms-layer', 'ortho', { url: URL });
      expect(sourceReads()).toBe(3); // shown again: read again
    } finally {
      vi.useRealTimers();
    }
  });

  it('wms-layer: says to save a new address first, since Get layers asks the saved server', async () => {
    const ctx = await activated();
    await field(ctx, 'wms-layer', '', { url: 'https://other.example/wms' });
    expect(screen.getByText('Get layers asks the saved server: save the new address first.')).toBeDefined();
  });

  it('wms-layer: a failed Get layers keeps the text field, with the reason', async () => {
    answers.post = { ...NO_CAPS, reason: null, capabilitiesReason: 'server not reached' };
    const ctx = await activated();
    await field(ctx, 'wms-layer', 'ortho', { url: URL });
    fireEvent.click(screen.getByRole('button', { name: 'Get layers' }));
    await act(() => Promise.resolve());
    await act(() => Promise.resolve());
    expect(screen.getByLabelText<HTMLInputElement>('Layer').value).toBe('ortho');
    expect(screen.getByText('server not reached')).toBeDefined();
  });

  it('wms-format: only JPEG and PNG can be chosen; the formats fmv does not read, and those not offered, are greyed', async () => {
    answers.get = CAPS;
    const ctx = await activated();
    await field(ctx, 'wms-layer', 'ortho', { url: URL }); // reads the source the two fields share
    await field(ctx, 'wms-format', 'image/png', { url: URL });
    expect(options('Format')).toEqual([
      { value: 'image/jpeg', label: 'image/jpeg — not offered', disabled: true },
      { value: 'image/png', label: 'image/png', disabled: false },
      { value: 'image/tiff', label: 'image/tiff — fmv does not read it', disabled: true },
    ]);
  });

  // CR-0056 addendum: the shell shows the property's title, so the controls hide their own label and
  // keep it for screen readers, the title itself (the owner, in PCA-fmv's session).
  it("shows the title once: each control's label is the property's title, hidden, and still finds the control", async () => {
    const wms = manifest.settings.properties.wms.properties;
    const hidden = (title: string) => screen.getByText(title).classList.contains('emc2-visually-hidden');
    const ctx = await activated();
    const layer = await field(ctx, 'wms-layer', 'ortho', { url: URL });
    expect(screen.getByLabelText(wms.layer.title).tagName).toBe('INPUT'); // before Get layers: the text field
    expect(hidden(wms.layer.title)).toBe(true);
    layer.unmount();
    answers.get = CAPS;
    await field(ctx, 'wms-layer', 'ortho', { url: URL });
    expect(screen.getByLabelText(wms.layer.title).tagName).toBe('SELECT'); // the server's layers
    expect(hidden(wms.layer.title)).toBe(true);
    await field(ctx, 'wms-format', 'image/png', { url: URL });
    expect(screen.getByLabelText(wms.format.title).tagName).toBe('SELECT');
    expect(hidden(wms.format.title)).toBe(true);
  });

  it('wms-format: before Get layers, JPEG and PNG', async () => {
    const ctx = await activated();
    await field(ctx, 'wms-format', undefined, { url: URL });
    expect(options('Format').map((o) => o.value)).toEqual(['image/jpeg', 'image/png']);
  });
});
