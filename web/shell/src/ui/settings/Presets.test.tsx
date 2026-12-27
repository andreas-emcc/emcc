import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settingsServices } from '../../testing/fakes.ts';
import { clickWhenOn } from '../../testing/wait.ts';
import { PluginSettingsView } from './PluginSettingsView.tsx';
import type { JsonObject } from './schema.ts';

/** SDK 1.10.0 (CR-0056 part 1): a group with two presets for two of its three fields, as fmv's video settings (F10). */
const VIDEO = {
  'x-emc2': {
    groups: [{
      id: 'video', label: 'Video', properties: ['width', 'rate', 'haze'], description: 'The picture.',
      presets: [
        { id: 'low-bandwidth', label: 'Low-bandwidth downlink', values: { width: 640, rate: 10 } },
        { id: 'hd', label: 'HD', values: { width: 1280, rate: 25 } },
      ],
    }],
  },
  properties: {
    name: { type: 'string', title: 'Name', maxLength: 64 },
    width: { type: 'integer', title: 'Width', minimum: 320, maximum: 3840, default: 1280 },
    rate: { type: 'integer', title: 'Rate', minimum: 1, maximum: 60, default: 25 },
    haze: { type: 'number', title: 'Haze', minimum: 0, maximum: 1, default: 0 },
  },
};
const SCHEMA = { type: 'object', ...VIDEO };
/** Point 4: the same group in a list item's side form. */
const LIST = { type: 'object', properties: { cameras: { type: 'array', default: [], items: { type: 'object', ...VIDEO, required: ['name'] } } } };

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

function show(schema: object, values: JsonObject, ...answers: Response[]) {
  const saves: unknown[] = [];
  let stored: unknown = values;
  const doFetch = vi.fn<typeof fetch>((_input, init) => {
    if ((init?.method ?? 'GET') === 'GET') return Promise.resolve(Response.json({ schema, values: stored }));
    const body: unknown = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined;
    saves.push(body);
    const next = answers.shift();
    if (next !== undefined) return Promise.resolve(next);
    stored = body;
    return Promise.resolve(Response.json({ values: stored }));
  });
  render(<PluginSettingsView pluginId="fmv" services={settingsServices(doFetch)} />);
  return saves;
}

const preset = () => screen.getByRole<HTMLSelectElement>('combobox', { name: 'Preset' });
const shown = (name: string) => screen.queryByRole('textbox', { name }) !== null;

describe('a group\'s presets in the generated form (SDK 1.10.0, CR-0056 part 1)', () => {
  it('shows the preset the saved values match, a value left to its default counted at it, and hides the fields it sets', async () => {
    show(SCHEMA, { name: 'cam' });
    await screen.findByRole('textbox', { name: 'Name' });
    expect(preset().value, 'width and rate at their defaults are HD').toBe('hd');
    expect([...preset().options].map((o) => o.text)).toEqual(['Low-bandwidth downlink', 'HD', 'Custom']);
    expect([shown('Width'), shown('Rate'), shown('Haze'), shown('Name')]).toEqual([false, false, true, true]);
  });

  it('sets the preset\'s fields when one is chosen, and saves them as any other change', async () => {
    const saves = show(SCHEMA, { name: 'cam', haze: 0.2 });
    await screen.findByRole('textbox', { name: 'Name' });
    fireEvent.change(preset(), { target: { value: 'low-bandwidth' } });
    expect(preset().value).toBe('low-bandwidth');
    expect(shown('Width')).toBe(false);
    await clickWhenOn(screen.getByRole<HTMLButtonElement>('button', { name: 'Save' }));
    await waitFor(() => { expect(saves).toEqual([{ name: 'cam', haze: 0.2, width: 640, rate: 10 }]); });
  });

  it('shows every field under Custom, from the values they have, and changes no value', async () => {
    const saves = show(SCHEMA, { name: 'cam', width: 640, rate: 10 });
    await screen.findByRole('textbox', { name: 'Name' });
    expect(preset().value).toBe('low-bandwidth');
    fireEvent.change(preset(), { target: { value: '' } });
    expect(preset().value).toBe('');
    expect(screen.getByRole<HTMLInputElement>('textbox', { name: 'Width' }).value).toBe('640');
    expect(screen.getByRole<HTMLInputElement>('textbox', { name: 'Rate' }).value).toBe('10');
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Save' }).disabled, 'nothing to save').toBe(true);
    expect(saves).toEqual([]);
  });

  it('shows Custom for values no preset has, and stays there while a field is typed into a preset\'s value (A1)', async () => {
    show(SCHEMA, { width: 800 });
    const width = await screen.findByRole<HTMLInputElement>('textbox', { name: 'Width' });
    expect(preset().value).toBe('');
    fireEvent.change(width, { target: { value: '640' } });
    fireEvent.change(screen.getByRole('textbox', { name: 'Rate' }), { target: { value: '10' } });
    expect(preset().value, 'still Custom').toBe('');
    expect([shown('Width'), shown('Rate')]).toEqual([true, true]);
    fireEvent.change(preset(), { target: { value: 'hd' } });
    expect([shown('Width'), shown('Rate')], 'chosen, it hides them again').toEqual([false, false]);
  });

  it('shows a field the preset sets when the server has a problem with it (A2), and the folded group says the preset', async () => {
    const refusal = Response.json({ problems: [{ path: '/rate', problem: 'must be at most 5' }] }, { status: 400 });
    show(SCHEMA, { width: 640, rate: 10 }, refusal);
    fireEvent.change(await screen.findByRole('textbox', { name: 'Name' }), { target: { value: 'cam' } });
    await clickWhenOn(screen.getByRole<HTMLButtonElement>('button', { name: 'Save' }));
    expect(await screen.findByText('must be at most 5')).toBeTruthy();
    expect([shown('Width'), shown('Rate')]).toEqual([false, true]);

    const group = preset().closest('details');
    if (group === null) throw new Error('no group');
    group.open = false;
    fireEvent(group, new Event('toggle'));
    expect(within(group).getByText('Preset Low-bandwidth downlink; 2 settings, 1 changed')).toBeTruthy();
  });

  it('works in a list item\'s side form too (point 4)', async () => {
    const saves = show(LIST, { cameras: [{ name: 'north' }] });
    fireEvent.click(await screen.findByRole('button', { name: 'Item 1' }));
    const item = within(screen.getByRole('complementary', { name: 'Item 1' }));
    const select = item.getByRole<HTMLSelectElement>('combobox', { name: 'Preset' });
    expect(select.value).toBe('hd');
    fireEvent.change(select, { target: { value: 'low-bandwidth' } });
    await clickWhenOn(item.getByRole<HTMLButtonElement>('button', { name: 'Save item' }));
    await waitFor(() => { expect(saves).toEqual([{ cameras: [{ name: 'north', width: 640, rate: 10 }] }]); });
  });
});
