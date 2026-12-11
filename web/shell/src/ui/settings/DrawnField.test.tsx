import type { SettingsFieldProps } from '@emc2/plugin-sdk';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settingsServices } from '../../testing/fakes.ts';
import type { SettingsFieldEntry } from '../store.ts';
import { PluginSettingsView } from './PluginSettingsView.tsx';
import type { JsonObject } from './schema.ts';

/** SDK 1.10.0 (CR-0056 part 2): a source whose layer fmv's web part draws (F9), on the page and in a list item. */
const SOURCE = {
  type: 'object',
  properties: {
    url: { type: 'string', title: 'Address', maxLength: 256 },
    layer: { type: 'string', title: 'Layer', description: 'The WMS layer the camera sees.', maxLength: 128, 'x-emc2': { field: 'wms-layer' } },
  },
};
const LIST = { type: 'object', properties: { sources: { type: 'array', default: [], items: { ...SOURCE, required: ['url'] } } } };

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const seen: Pick<SettingsFieldProps, 'value' | 'siblings'>[] = [];

/** A drawn field as a plugin writes one: a select of what it got, with the siblings in a note. */
function LayerField(props: SettingsFieldProps) {
  const { value, siblings } = props;
  seen.push({ value, siblings });
  return (
    <>
      <select aria-label="WMS layer" value={typeof value === 'string' ? value : ''} onChange={(e) => { props.onChange(e.target.value); }}>
        <option value="">None</option>
        <option value="roads">roads</option>
        <option value="rivers">rivers</option>
      </select>
      <p>{`From ${typeof siblings.url === 'string' ? siblings.url : ''}`}</p>
    </>
  );
}

function Broken(): never {
  throw new Error('no capabilities');
}

const entry = (component: SettingsFieldEntry['field']['component'], name = 'wms-layer', key = 'fmv/field/1'): SettingsFieldEntry => ({
  key, pluginId: 'fmv', field: { name, component },
});

function show(schema: object, values: JsonObject, fields: readonly SettingsFieldEntry[]) {
  const saves: unknown[] = [];
  let stored: unknown = values;
  const doFetch = vi.fn<typeof fetch>((_input, init) => {
    if ((init?.method ?? 'GET') === 'GET') return Promise.resolve(Response.json({ schema, values: stored }));
    stored = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined;
    saves.push(stored);
    return Promise.resolve(Response.json({ values: stored }));
  });
  const view = render(<PluginSettingsView pluginId="fmv" services={settingsServices(doFetch)} fields={fields} />);
  return { saves, rerender: (next: readonly SettingsFieldEntry[]) => { view.rerender(<PluginSettingsView pluginId="fmv" services={settingsServices(doFetch)} fields={next} />); } };
}

/**
 * fmv's criterion 53 (brief function 36; F9 on integration/sdk-v1.10 101095d6): the shell's fallback. As fmv's `wms`
 * object: two drawn fields inside it, each shown only while the source is on (`visibleWhen`, which a drawn field
 * keeps), the format an enum.
 */
const FMV = {
  type: 'object',
  properties: {
    wms: {
      type: 'object', title: 'WMS source',
      properties: {
        enabled: { type: 'boolean', title: 'Use a WMS server', default: false },
        url: { type: 'string', title: 'Address', maxLength: 512 },
        layer: { type: 'string', title: 'Layer', minLength: 1, maxLength: 256,
          'x-emc2': { field: 'wms-layer', visibleWhen: { property: 'enabled', in: [true] } } },
        format: { title: 'Format', enum: ['image/jpeg', 'image/png'], default: 'image/jpeg',
          'x-emc2': { field: 'wms-format', visibleWhen: { property: 'enabled', in: [true] } } },
      },
    },
  },
};

function FormatField({ value, onChange }: SettingsFieldProps) {
  return (
    <select aria-label="Tile format" value={typeof value === 'string' ? value : ''} onChange={(e) => { onChange(e.target.value); }}>
      <option value="image/jpeg">JPEG</option>
      <option value="image/png">PNG</option>
    </select>
  );
}

describe('fmv\'s drawn WMS fields without fmv\'s web part (its criterion 53: the shell\'s fallback)', () => {
  const on = { wms: { enabled: true, url: 'http://wms.test/wms', layer: 'roads', format: 'image/png' } };

  it('draws the generated text field and select, nested in the wms object, while the source is on', async () => {
    show(FMV, on, []);
    expect((await screen.findByRole<HTMLInputElement>('textbox', { name: 'Layer' })).value).toBe('roads');
    expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Format' }).selectedOptions[0]?.textContent).toBe('image/png');
  });

  it('hides both, drawn or generated, while the source is off (visibleWhen)', async () => {
    show(FMV, { wms: { ...on.wms, enabled: false } }, []);
    await screen.findByRole('textbox', { name: 'Address' });
    expect(screen.queryByRole('textbox', { name: 'Layer' })).toBeNull();
    expect(screen.queryByRole('combobox', { name: 'Format' })).toBeNull();
    cleanup();

    show(FMV, { wms: { ...on.wms, enabled: false } }, [entry(LayerField), entry(FormatField, 'wms-format', 'fmv/field/2')]);
    await screen.findByRole('textbox', { name: 'Address' });
    expect(screen.queryByRole('combobox', { name: 'WMS layer' })).toBeNull();
    expect(screen.queryByRole('combobox', { name: 'Tile format' })).toBeNull();
  });

  it('draws fmv\'s components while registered, and the generated fields again once they are unsubscribed', async () => {
    const { rerender } = show(FMV, on, [entry(LayerField), entry(FormatField, 'wms-format', 'fmv/field/2')]);
    expect(await screen.findByRole('combobox', { name: 'WMS layer' })).toBeTruthy();
    expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Tile format' }).value).toBe('image/png');
    expect(seen.at(-1)?.siblings, 'the wms object\'s other values').toEqual({ enabled: true, url: 'http://wms.test/wms', format: 'image/png' });

    rerender([]);
    expect((await screen.findByRole<HTMLInputElement>('textbox', { name: 'Layer' })).value).toBe('roads');
    expect(screen.getByRole<HTMLSelectElement>('combobox', { name: 'Format' }).selectedOptions[0]?.textContent).toBe('image/png');
    expect(screen.queryByRole('combobox', { name: 'WMS layer' })).toBeNull();
  });
});

describe('a settings field the plugin draws (SDK 1.10.0, CR-0056 part 2)', () => {
  it('draws the component with the property\'s title, hint and info around it; it gets the value and siblings, and its change is saved', async () => {
    seen.length = 0;
    const { saves } = show(SOURCE, { url: 'http://wms.test/wms', layer: 'roads' }, [entry(LayerField)]);
    const group = await screen.findByRole('group', { name: 'Layer' });
    expect(within(group).getByText(/^The WMS layer the camera sees. At most 128 characters.$/)).toBeTruthy();
    expect(within(group).getByText('From http://wms.test/wms')).toBeTruthy();
    expect(seen.at(-1)?.value).toBe('roads');
    expect(seen.at(-1)?.siblings, 'the others only, read only').toEqual({ url: 'http://wms.test/wms' });
    expect(screen.queryByRole('textbox', { name: 'Layer' }), 'not the generated input').toBeNull();

    fireEvent.change(within(group).getByRole('combobox', { name: 'WMS layer' }), { target: { value: 'rivers' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    // The save went past the shared 5 s in a loaded whole run (2026-12-08), as Forms.test.tsx's did
    await waitFor(() => { expect(saves).toEqual([{ url: 'http://wms.test/wms', layer: 'rivers' }]); }, { timeout: 15_000 });
  });

  it('draws the generated input without the component: another name, another plugin\'s, or none', async () => {
    show(SOURCE, { url: 'u', layer: 'roads' }, [entry(LayerField, 'other-field'), { ...entry(LayerField), pluginId: 'gmti' }]);
    expect((await screen.findByRole<HTMLInputElement>('textbox', { name: 'Layer' })).value).toBe('roads');
    expect(screen.queryByRole('combobox', { name: 'WMS layer' })).toBeNull();
  });

  it('draws the generated input in place of a component that throws, logs it with the plugin\'s id, and tries a new registration again', async () => {
    const logged = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    const { rerender } = show(SOURCE, { url: 'u', layer: 'roads' }, [entry(Broken)]);
    expect((await screen.findByRole<HTMLInputElement>('textbox', { name: 'Layer' })).value).toBe('roads');
    expect(logged.mock.calls.map((c) => String(c[0]))).toContain(
      "[core-shell] fmv's settings field wms-layer failed: no capabilities; the form draws the setting itself",
    );

    rerender([entry(LayerField, 'wms-layer', 'fmv/field/2')]);
    expect(await screen.findByRole('combobox', { name: 'WMS layer' })).toBeTruthy();
    expect(screen.queryByRole('textbox', { name: 'Layer' })).toBeNull();
  });

  it('gives a field in a list item the item\'s values as its siblings, and saves the item', async () => {
    seen.length = 0;
    const { saves } = show(LIST, { sources: [{ url: 'http://a.test/wms', layer: 'roads' }] }, [entry(LayerField)]);
    fireEvent.click(await screen.findByRole('button', { name: 'Item 1' }));
    const item = within(screen.getByRole('complementary', { name: 'Item 1' }));
    expect(item.getByText('From http://a.test/wms')).toBeTruthy();
    expect(seen.at(-1)?.siblings).toEqual({ url: 'http://a.test/wms' });
    fireEvent.change(item.getByRole('combobox', { name: 'WMS layer' }), { target: { value: 'rivers' } });
    fireEvent.click(item.getByRole('button', { name: 'Save item' }));
    await waitFor(() => { expect(saves).toEqual([{ sources: [{ url: 'http://a.test/wms', layer: 'rivers' }] }]); });
  });
});
