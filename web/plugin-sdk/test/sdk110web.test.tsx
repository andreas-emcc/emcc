// @vitest-environment jsdom
// SDK 1.10.0 parts 1, 2 and 5 (CR-0056, owner AFS A; TQ2 A): presets, a field the plugin draws, the overlays' note;
// and the addendum (AJE A): a hidden inner label.
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import {
  ColorField, Select, Slider, TextField,
  MAX_PRESETS, applyPreset, formSections, matchingPreset, settingsField, settingsHintsProblem,
  type SettingsFieldProps, type SettingsGroup, type SettingsSchema,
} from '../src/index.ts';
import { createFakeContext } from '../src/testing/index.ts';

const repo = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..');
const example = JSON.parse(readFileSync(join(repo, 'model/examples/valid/manifest-settings-presets-and-field.json'), 'utf8')) as { settings: SettingsSchema };
const outputs = example.settings.properties!.outputs!;
const output = outputs.items!;
const picture = output['x-emc2']!.groups![0]!;

const page = (properties: Record<string, unknown>, groups?: unknown[]) => ({ type: 'object', properties, ...(groups ? { 'x-emc2': { groups } } : {}) });
const numbers = { a: { type: 'integer', minimum: 0, maximum: 10 }, b: { type: 'string', maxLength: 4 }, c: { type: 'boolean' } };
const withPresets = (presets: unknown) => page(numbers, [{ id: 'g', label: 'G', properties: ['a', 'b'], presets }]);

describe('presets (part 1)', () => {
  it('the data model example has valid hints, and its section carries the presets', () => {
    expect(settingsHintsProblem(example.settings)).toBeNull();
    const section = formSections(output, outputs).find((s) => s.id === 'picture')!;
    expect(section.presets?.map((p) => p.id)).toEqual(['low-bandwidth', 'hd']);
    expect(formSections(link()).every((s) => s.presets === undefined)).toBe(true);
  });

  it('matchingPreset: the first preset whose values all equal the fields, else null for Custom', () => {
    expect(matchingPreset(picture, { width: 640, height: 360, rate: 10, bitrate: 500, haze: 30 })).toBe('low-bandwidth');
    expect(matchingPreset(picture, { width: 640, height: 360, rate: 10, bitrate: 501 })).toBeNull();
    expect(matchingPreset(picture, { width: 640, height: 360, rate: 10.0000001, bitrate: 500 })).toBeNull();
    // a field absent from the values counts at its default, when the schema is given
    expect(matchingPreset(picture, {})).toBeNull();
    expect(matchingPreset(picture, {}, output)).toBe('hd');
    expect(matchingPreset(picture, { width: 640 }, output)).toBeNull();
    const twice: SettingsGroup = { id: 'g', label: 'G', properties: ['a'], presets: [{ id: 'one', label: 'One', values: { a: 1 } }, { id: 'also', label: 'Also', values: { a: 1 } }] };
    expect(matchingPreset(twice, { a: 1 })).toBe('one');
    expect(matchingPreset({ properties: [] } as unknown as SettingsGroup, { a: 1 })).toBeNull();
  });

  it('matchingPreset compares JSON values: objects by their keys in any order, arrays in order', () => {
    const g: SettingsGroup = { id: 'g', label: 'G', properties: ['o', 'l'], presets: [{ id: 'p', label: 'P', values: { o: { x: 1, y: [1, 2] }, l: ['a', 'b'] } }] };
    expect(matchingPreset(g, { o: { y: [1, 2], x: 1 }, l: ['a', 'b'] })).toBe('p');
    expect(matchingPreset(g, { o: { x: 1, y: [2, 1] }, l: ['a', 'b'] })).toBeNull();
    expect(matchingPreset(g, { o: { x: 1, y: [1, 2], z: 0 }, l: ['a', 'b'] })).toBeNull();
    expect(matchingPreset(g, { o: { x: '1', y: [1, 2] }, l: ['a', 'b'] })).toBeNull();
  });

  it('applyPreset sets the preset\'s fields and keeps the others; Custom changes nothing', () => {
    const before = { name: 'down', width: 1280, height: 720, rate: 25, bitrate: 4000, haze: 30 };
    const after = applyPreset(picture, 'low-bandwidth', before);
    expect(after).toEqual({ name: 'down', width: 640, height: 360, rate: 10, bitrate: 500, haze: 30 });
    expect(before.width).toBe(1280);
    expect(matchingPreset(picture, after)).toBe('low-bandwidth');
    const custom = applyPreset(picture, null, before);
    expect(custom).toEqual(before);
    expect(custom).not.toBe(before);
    expect(() => applyPreset(picture, 'uhd', before)).toThrow(RangeError);
  });

  it('applyPreset copies object values, so the draft never shares the preset\'s', () => {
    const g: SettingsGroup = { id: 'g', label: 'G', properties: ['o'], presets: [{ id: 'p', label: 'P', values: { o: { x: 1 } } }] };
    const after = applyPreset(g, 'p', {}) as { o: { x: number } };
    after.o.x = 2;
    expect((g.presets![0]!.values.o as { x: number }).x).toBe(1);
  });

  it('settingsHintsProblem checks the presets\' shape and limits', () => {
    const preset = (extra: Record<string, unknown> = {}) => ({ id: 'low', label: 'Low', values: { a: 1 }, ...extra });
    expect(settingsHintsProblem(withPresets([preset()]))).toBeNull();
    const at = '/x-emc2: groups 0\'s presets ';
    expect(settingsHintsProblem(withPresets([]))).toBe(`${at}is not a list of 1 to ${MAX_PRESETS} presets`);
    expect(settingsHintsProblem(withPresets(Array.from({ length: 17 }, (_, i) => preset({ id: `p${i}` }))))).toMatch(/1 to 16 presets/);
    expect(settingsHintsProblem(withPresets(Array.from({ length: 16 }, (_, i) => preset({ id: `p${i}` }))))).toBeNull();
    expect(settingsHintsProblem(withPresets({}))).toMatch(/is not a list/);
    expect(settingsHintsProblem(withPresets(['low']))).toBe(`${at}0 is not an object`);
    expect(settingsHintsProblem(withPresets([preset({ colour: 'red' })]))).toBe(`${at}0 has an unknown key`);
    for (const id of ['', 'Low', 'low_band', '-low', 'low-', 'low--band', '1low', 'a'.repeat(33)]) {
      expect(settingsHintsProblem(withPresets([preset({ id })])), id).toMatch(/id is not 1 to 32 lower case words/);
    }
    expect(settingsHintsProblem(withPresets([preset({ id: 'a'.repeat(32) }), preset({ id: 'low-band-2' })]))).toBeNull();
    expect(settingsHintsProblem(withPresets([preset(), preset({ label: 'Other' })]))).toBe(`${at}1's id low is used twice`);
    expect(settingsHintsProblem(withPresets([preset({ label: '' })]))).toMatch(/label is not 1 to 32/);
    expect(settingsHintsProblem(withPresets([preset({ label: 'x'.repeat(33) })]))).toMatch(/label is not 1 to 32/);
    expect(settingsHintsProblem(withPresets([preset({ values: {} })]))).toBe(`${at}0's values is not an object of at least one property`);
    expect(settingsHintsProblem(withPresets([preset({ values: { c: true } })]))).toBe(`${at}0 sets c, not a property of the group`);
  });

  it('settingsHintsProblem checks each preset value against its property\'s schema', () => {
    const value = (values: Record<string, unknown>) => settingsHintsProblem(withPresets([{ id: 'p', label: 'P', values }]));
    expect(value({ a: 10, b: 'abcd' })).toBeNull();
    expect(value({ a: 11 })).toBe('/x-emc2: groups 0\'s presets 0\'s value of a is above 10');
    expect(value({ a: -1 })).toMatch(/value of a is below 0/);
    expect(value({ a: 1.5 })).toMatch(/value of a is not of type integer/);
    expect(value({ a: '1' })).toMatch(/value of a is not of type integer/);
    expect(value({ b: 'abcde' })).toMatch(/value of b is longer than 4/);
    const one = (schema: Record<string, unknown>, v: unknown) => settingsHintsProblem(page({ x: schema }, [{ id: 'g', label: 'G', properties: ['x'], presets: [{ id: 'p', label: 'P', values: { x: v } }] }]));
    expect(one({ enum: ['udp', 'tcp'] }, 'udp')).toBeNull();
    expect(one({ enum: ['udp', 'tcp'] }, 'ftp')).toMatch(/is not in its enum/);
    expect(one({ const: 7 }, 8)).toMatch(/is not its const/);
    expect(one({ type: 'string', pattern: '^[a-z]+$' }, 'Abc')).toMatch(/does not match/);
    expect(one({ type: 'string', pattern: '(' }, 'a')).toMatch(/its pattern \( is not a valid regular expression/);
    expect(one({ type: 'string', minLength: 2 }, 'ä')).toMatch(/shorter than 2/);
    expect(one({ type: 'number', exclusiveMinimum: 0 }, 0)).toMatch(/not above 0/);
    expect(one({ type: 'number', exclusiveMaximum: 1 }, 1)).toMatch(/not below 1/);
    expect(one({ type: 'number', multipleOf: 0.1 }, 0.3)).toBeNull();
    expect(one({ type: 'number', multipleOf: 0.5 }, 0.3)).toMatch(/not a multiple of 0.5/);
    expect(one({ type: ['integer', 'null'] }, null)).toBeNull();
    expect(one({ type: 'array', items: { type: 'integer' }, maxItems: 2 }, [1, 2])).toBeNull();
    expect(one({ type: 'array', items: { type: 'integer' }, maxItems: 2 }, [1, 2, 3])).toMatch(/more than 2 items/);
    expect(one({ type: 'array', items: { type: 'integer' } }, [1, 'x'])).toMatch(/item 1 is not of type integer/);
    expect(one({ type: 'array', uniqueItems: true }, [1, 1])).toMatch(/an item twice/);
    const object = { type: 'object', properties: { url: { type: 'string' } }, required: ['url'], additionalProperties: false };
    expect(one(object, { url: 'https://a' })).toBeNull();
    expect(one(object, {})).toMatch(/has no url/);
    expect(one(object, { url: 'u', extra: 1 })).toMatch(/\.extra is refused by its schema/);
    expect(one(object, { url: 1 })).toMatch(/\.url is not of type string/);
    // keywords a settings field does not use are left to ECore's check at save
    expect(one({ type: 'string', format: 'hostname' }, 'not a host name')).toBeNull();
  });

  it('presets in a list item\'s groups are checked as on the page', () => {
    const list = (values: Record<string, unknown>) => settingsHintsProblem(page({
      links: { type: 'array', items: { type: 'object', properties: numbers, 'x-emc2': { groups: [{ id: 'g', label: 'G', properties: ['a'], presets: [{ id: 'p', label: 'P', values }] }] } } },
    }));
    expect(list({ a: 3 })).toBeNull();
    expect(list({ a: 30 })).toBe('/properties/links/items/x-emc2: groups 0\'s presets 0\'s value of a is above 10');
  });
});

describe('a field the plugin draws (part 2)', () => {
  it('settingsField gives the mark\'s name, or null', () => {
    expect(settingsField(example.settings.properties!.source!)).toBe('wms-source');
    expect(settingsField(output.properties!.width!)).toBeNull();
  });

  it('settingsHintsProblem checks the name, that it sits on a property, and refuses enabledWhen on it', () => {
    const field = (hints: Record<string, unknown>) => settingsHintsProblem(page({ mode: { type: 'string' }, wms: { type: 'object', properties: {}, 'x-emc2': hints } }));
    expect(field({ field: 'wms-source' })).toBeNull();
    expect(field({ field: 'wms-source', visibleWhen: { property: 'mode', in: ['wms'] }, width: 'full', hint: 'Get the layers' })).toBeNull();
    for (const name of ['', 'WMS', 'wms_source', 'wms-', 'x'.repeat(33), 7]) {
      expect(field({ field: name }), String(name)).toBe('/properties/wms/x-emc2: field is not 1 to 32 lower case words joined by -');
    }
    expect(field({ field: 'wms-source', enabledWhen: { property: 'mode', in: ['wms'] } })).toBe('/properties/wms/x-emc2: field is drawn by the plugin, so it cannot carry enabledWhen');
    expect(settingsHintsProblem({ type: 'object', properties: {}, 'x-emc2': { field: 'page' } })).toBe('/x-emc2: field is not on a property');
    const inItem = settingsHintsProblem(page({ links: { type: 'array', items: { type: 'object', properties: { url: { type: 'string', 'x-emc2': { field: 'wms-url' } } } } } }));
    expect(inItem).toBeNull();
    expect(settingsHintsProblem(page({ links: { type: 'array', items: { type: 'object', properties: {}, 'x-emc2': { field: 'row' } } } }))).toBe('/properties/links/items/x-emc2: field is not on a property');
  });

  it('the fake context keeps the registered components by name; a second one of a name replaces the first', () => {
    const ctx = createFakeContext();
    const A = () => <p>a</p>;
    const B = () => <p>b</p>;
    expect(ctx.ui.addSettingsField).toBeTypeOf('function');
    const offA = ctx.ui.addSettingsField({ name: 'wms-source', component: A });
    expect(ctx.settingsFields.get('wms-source')?.component).toBe(A);
    const offB = ctx.ui.addSettingsField({ name: 'wms-source', component: B });
    expect(ctx.settingsFields.get('wms-source')?.component).toBe(B);
    offA();
    expect(ctx.settingsFields.get('wms-source')?.component).toBe(B);
    offB();
    expect(ctx.settingsFields.has('wms-source')).toBe(false);
  });

  it('settingsFieldProps gives value, siblings and onChange only, and records the changes', () => {
    const ctx = createFakeContext();
    function Url({ value, onChange, siblings }: SettingsFieldProps) {
      return <button type="button" onClick={() => onChange({ url: `${String((value as { url: string }).url)}/wms` })}>{String(siblings.name)}</button>;
    }
    const props = ctx.settingsFieldProps('wms-source', { value: { url: 'https://a' }, siblings: { name: 'north' } });
    expect(Object.keys(props).sort()).toEqual(['onChange', 'siblings', 'value']);
    render(<Url {...props} />);
    screen.getByRole('button', { name: 'north' }).click();
    expect(ctx.settingsFieldChanges).toEqual([{ name: 'wms-source', value: { url: 'https://a/wms' } }]);
    const empty = ctx.settingsFieldProps('wms-source');
    expect(empty.value).toBeUndefined();
    expect(empty.siblings).toEqual({});
  });
});

describe('the overlays\' note (part 5)', () => {
  it('addMapPaneOverlay\'s TSDoc says the shell hides overlays in Settings and Monitor and keeps them mounted', () => {
    const source = readFileSync(join(repo, 'web/plugin-sdk/src/context.ts'), 'utf8');
    const doc = source.slice(source.lastIndexOf('/**', source.indexOf('addMapPaneOverlay(overlay: MapPaneOverlay)')), source.indexOf('addMapPaneOverlay(overlay: MapPaneOverlay)'));
    expect(doc).toContain('hides every map pane overlay while Settings');
    expect(doc).toContain('keeps it mounted');
  });
});

describe('a hidden inner label (CR-0056 addendum, AJE A)', () => {
  const none = () => undefined;
  const fields = (hideLabel?: boolean) => {
    const hide = hideLabel === undefined ? {} : { hideLabel };
    return (
      <>
        <TextField label="Layer name" value="roads" onChange={none} {...hide} />
        <ColorField label="Fill colour" value="#1f3a93" onChange={none} {...hide} />
        <Select label="Image format" value="png" options={[{ value: 'png', label: 'PNG' }]} onChange={none} {...hide} />
        <Slider label="Dim" value={3} min={0} max={10} onChange={none} {...hide} />
      </>
    );
  };
  const names = ['Layer name', 'Fill colour', 'Image format', 'Dim'];
  const labelOf = (name: string) => screen.getAllByText(name).find((e) => e.classList.contains('emc2-field-label'))!;

  it('hideLabel keeps each label as the control\'s name and marks it visually hidden', () => {
    const { unmount } = render(fields(true));
    expect((screen.getByLabelText('Layer name') as HTMLInputElement).value).toBe('roads');
    expect((screen.getByLabelText('Fill colour') as HTMLInputElement).value).toBe('#1f3a93');
    expect(screen.getByLabelText('Fill colour, picker')).toBeTruthy();
    expect(screen.getByRole('combobox', { name: 'Image format' })).toBeTruthy();
    expect(screen.getByRole('slider', { name: /^Dim\b/ })).toBeTruthy();
    for (const name of names) expect(labelOf(name).classList.contains('emc2-visually-hidden')).toBe(true);
    unmount();
  });

  it('without hideLabel, or with false, the labels show as before', () => {
    const { unmount } = render(fields());
    for (const name of names) expect(labelOf(name).className).toBe('emc2-field-label');
    unmount();
    const second = render(fields(false));
    for (const name of names) expect(labelOf(name).className).toBe('emc2-field-label');
    expect(screen.getByRole('slider', { name: /^Dim\b/ })).toBeTruthy();
    second.unmount();
  });
});

function link(): SettingsSchema {
  return { type: 'object', properties: { a: { type: 'integer' } }, 'x-emc2': { groups: [{ id: 'g', label: 'G', properties: ['a'] }] } };
}
