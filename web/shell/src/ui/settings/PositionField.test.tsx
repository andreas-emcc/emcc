import type { CoordinateFormat, CoordinateService, HeightService, MapObject, Position, SharedState, Unsubscribe } from '@emc2/plugin-sdk';
import { createFakeHeightService, createFakeMapView, type FakeMapView } from '@emc2/plugin-sdk/testing';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settingsServices } from '../../testing/fakes.ts';
import { PluginSettingsView } from './PluginSettingsView.tsx';
import type { PositionServices } from './position.ts';
import type { JsonObject } from './schema.ts';

/** M12 C5 (ADR-0075): both shapes, as `mavlink`'s `home` and `map-view-2d`'s `initialCenter` have them. */
const SCHEMA = {
  type: 'object',
  properties: {
    home: {
      title: 'Home', type: 'object', 'x-emc2': { kind: 'position' }, additionalProperties: false, required: ['longitude', 'latitude'],
      properties: {
        longitude: { type: 'number', minimum: -180, maximum: 180 },
        latitude: { type: 'number', minimum: -90, maximum: 90 },
        height: { type: 'number', minimum: -1000, maximum: 10000, default: 0 },
      },
    },
    centre: { title: 'Start centre', type: 'array', items: { type: 'number' }, minItems: 2, maxItems: 2, 'x-emc2': { kind: 'position' }, default: [15, 62] },
  },
};

// A point where latitude is not longitude (ADR-0075's tests), and its text in each of the coordinates plugin's formats
const HERE: Position = [14.636812, 63.179202];
const TEXTS: Readonly<Record<CoordinateFormat, string>> = {
  dd: '63.179202°N 14.636812°E', dms: '63°10′45.1″N 14°38′12.5″E', utm: '33V 431234 7008765', mgrs: '33VWL 31234 08765',
};

/** A coordinates service that knows HERE in every format, and any other position as "lat N lon E". */
function coordinatesService(): CoordinateService & { readonly chosenFormat: SharedState<CoordinateFormat> } {
  let format: CoordinateFormat = 'dms';
  const listeners = new Set<(f: CoordinateFormat) => void>();
  const chosenFormat: SharedState<CoordinateFormat> = {
    get value() { return format; },
    set(f) { format = f; listeners.forEach((l) => { l(f); }); },
    onChange(l): Unsubscribe { listeners.add(l); return () => { listeners.delete(l); }; },
  };
  return {
    format(p, f = format) { return p[0] === HERE[0] && p[1] === HERE[1] ? TEXTS[f] : `${String(p[1])} N ${String(p[0])} E`; },
    parse(text) {
      if (Object.values(TEXTS).includes(text.trim())) return { position: HERE };
      const m = /^\s*(-?[\d.]+) N (-?[\d.]+) E\s*$/.exec(text);
      return m === null ? { error: 'Not a position the coordinates plugin reads.' } : { position: [Number(m[2]), Number(m[1])] };
    },
    chosenFormat,
  };
}

interface Options {
  readonly coordinates?: CoordinateService | null;
  readonly heights?: HeightService | null;
  readonly map?: FakeMapView | null;
  readonly seen?: boolean;
  readonly objects?: readonly MapObject[];
  readonly pick?: Position | null;
}

function positions(o: Options): PositionServices & { readonly picks: string[] } {
  const picks: string[] = [];
  return {
    picks,
    coordinates: () => Promise.resolve(o.coordinates ?? null),
    heights: () => Promise.resolve(o.heights ?? null),
    mapView: () => Promise.resolve(o.map ?? null),
    objects: (ids) => Promise.resolve({ found: (o.objects ?? []).filter((x) => ids.includes(x.id)), missing: [] }),
    mapSeen: () => o.seen ?? true,
    pick: (label) => { picks.push(label); return Promise.resolve(o.pick ?? null); },
  };
}

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const STORED = { home: { longitude: 15, latitude: 62, height: 120 } };

function show(values: JsonObject, services: PositionServices | null) {
  const saves: unknown[] = [];
  let stored: unknown = values;
  const doFetch = vi.fn<typeof fetch>((_input, init) => {
    if ((init?.method ?? 'GET') === 'GET') return Promise.resolve(Response.json({ schema: SCHEMA, values: stored }));
    stored = typeof init?.body === 'string' ? JSON.parse(init.body) : undefined;
    saves.push(stored);
    return Promise.resolve(Response.json({ values: stored }));
  });
  const base = settingsServices(doFetch);
  render(<PluginSettingsView pluginId="mavlink" services={services === null ? base : { ...base, positions: services }} />);
  return saves;
}

/** Save is on once the form has counted the edit (its drafts store): then it is clicked. */
async function save() {
  const button = screen.getByRole<HTMLButtonElement>('button', { name: 'Save' });
  await waitFor(() => { expect(button.disabled).toBe(false); });
  fireEvent.click(button);
}

/** The map buttons come with the map view service, a moment after the form: found, not got. */
const mapButtons = async () => { await within(await screen.findByRole('group', { name: 'Home' })).findByRole('button', { name: 'Map centre' }); };
const box = (name: string) => screen.getByRole<HTMLInputElement>('textbox', { name });
const field = (name: string) => within(screen.getByRole('group', { name }));
const type = (name: string, text: string) => {
  fireEvent.change(box(name), { target: { value: text } });
  fireEvent.keyDown(box(name), { key: 'Enter' });
};

describe('the position field without the coordinates plugin (ADR-0075 point 2)', () => {
  it('takes decimal degrees, longitude first, says so, and saves the array shape', async () => {
    const saves = show({}, null);
    expect((await screen.findByRole<HTMLInputElement>('textbox', { name: 'Start centre' })).value).toBe('15.000000, 62.000000');
    expect(field('Start centre').getByText('Not set: the default applies, Longitude 15.000000°, latitude 62.000000° (WGS84).')).toBeTruthy();
    expect(field('Start centre').getByText(/^Decimal degrees, longitude first: the coordinates plugin/)).toBeTruthy();
    expect(field('Start centre').queryByRole('button', { name: 'Map centre' }), 'no map buttons without a map').toBeNull();

    type('Start centre', '14.636812, 63.179202');
    expect(await field('Start centre').findByText('Longitude 14.636812°, latitude 63.179202° (WGS84)')).toBeTruthy();
    expect(box('Start centre').value).toBe('14.636812, 63.179202');
    await save();
    await waitFor(() => { expect(saves).toEqual([{ centre: [14.636812, 63.179202] }]); });
  });

  it('marks text it cannot read, and a position outside the setting\'s range, and the form cannot be saved', async () => {
    show(STORED, null);
    await screen.findByRole('textbox', { name: 'Home' });
    type('Home', 'east of the lake');
    expect(await field('Home').findByText(/^Write the longitude and the latitude in decimal degrees/)).toBeTruthy();
    expect(box('Home').getAttribute('aria-invalid')).toBe('true');
    expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Save' }).disabled).toBe(true);

    type('Home', '200, 95');
    expect(await field('Home').findByText(/^Outside the range this setting allows\./)).toBeTruthy();
    expect(field('Home').getByText('Longitude 15.000000°, latitude 62.000000° (WGS84)'), 'the stored one stays').toBeTruthy();
  });
});

describe('the position field with the coordinates plugin (ADR-0075 point 2)', () => {
  it('reads every format the plugin reads into the object shape, keeping the height, round trip at a point where latitude is not longitude', async () => {
    const coordinates = coordinatesService();
    // the service comes from the plugins, a moment after the form; held back here until the loading moment is checked
    // (it came first in a whole run, 2026-12-20): then the box shows the position in its format
    let arrive: (service: CoordinateService) => void = () => undefined;
    const held = new Promise<CoordinateService>((resolve) => { arrive = resolve; });
    const saves = show(STORED, { ...positions({}), coordinates: () => held });
    await screen.findByRole('textbox', { name: 'Home' });
    expect(field('Home').getByText(/^Decimal degrees, longitude first, until the coordinates plugin/), 'while it loads the shell reads, longitude first').toBeTruthy();
    expect(field('Home').queryByText(/latitude first/), 'not said before it is true').toBeNull();
    arrive(coordinates);
    await waitFor(() => { expect(box('Home').value).toBe('62 N 15 E'); });
    expect(field('Home').getByText(/Two numbers without letters: latitude first\./), 'the plugin\'s order, said at the box (owner AWR A)').toBeTruthy();
    for (const format of ['dd', 'dms', 'utm', 'mgrs'] as const) {
      type('Home', TEXTS[format]);
      expect(await field('Home').findByText('Longitude 14.636812°, latitude 63.179202° (WGS84)'), format).toBeTruthy();
      expect(box('Home').value, 'shown back in the chosen format').toBe(TEXTS.dms);
    }
    act(() => { coordinates.chosenFormat.set('mgrs'); });
    expect(box('Home').value, 'the user\'s format changed').toBe(TEXTS.mgrs);
    await save();
    await waitFor(() => { expect(saves).toEqual([{ home: { longitude: 14.636812, latitude: 63.179202, height: 120 } }]); });
  });

  it('says what the plugin could not read', async () => {
    show(STORED, positions({ coordinates: coordinatesService() }));
    await screen.findByRole('textbox', { name: 'Home' });
    await waitFor(() => { expect(box('Home').value).toBe('62 N 15 E'); });
    type('Home', 'by the old mill');
    expect(await field('Home').findByText('Not a position the coordinates plugin reads.')).toBeTruthy();
  });
});

const POINT = (id: string, position: Position) => ({ id: id, geometry: { type: 'Point', coordinates: position } } as unknown as MapObject);

describe('the position field\'s map buttons (ADR-0075 points 2 and 3)', () => {
  it('takes the centre of the last workspace\'s map, and the one selected object\'s position, saying when there is none', async () => {
    const map = createFakeMapView();
    map.setViewport({ ...map.viewport, center: HERE });
    const saves = show({}, positions({ map, objects: [POINT('a0000000-0000-7000-8000-000000000001', [17.25, 60.5])] }));
    await mapButtons();
    fireEvent.click(field('Home').getByRole('button', { name: 'Map centre' }));
    expect(await field('Home').findByText('Longitude 14.636812°, latitude 63.179202° (WGS84)')).toBeTruthy();

    fireEvent.click(field('Home').getByRole('button', { name: 'Selected object' }));
    expect(await field('Home').findByText('No object is selected on the map.')).toBeTruthy();
    act(() => { map.selection.set(['a0000000-0000-7000-8000-000000000001', 'b0000000-0000-7000-8000-000000000002']); });
    fireEvent.click(field('Home').getByRole('button', { name: 'Selected object' }));
    expect(await field('Home').findByText('2 objects are selected on the map: select one.')).toBeTruthy();
    act(() => { map.selection.set(['a0000000-0000-7000-8000-000000000001']); });
    fireEvent.click(field('Home').getByRole('button', { name: 'Selected object' }));
    expect(await field('Home').findByText('Longitude 17.250000°, latitude 60.500000° (WGS84)')).toBeTruthy();
    await save();
    await waitFor(() => { expect(saves).toEqual([{ home: { longitude: 17.25, latitude: 60.5 } }]); });
  });

  it('picks on the map for the field, and a cancelled pick changes nothing', async () => {
    const services = positions({ map: createFakeMapView(), pick: [16.5, 61.25] });
    show(STORED, services);
    await mapButtons();
    fireEvent.click(field('Home').getByRole('button', { name: 'Pick on map' }));
    expect(await field('Home').findByText('Longitude 16.500000°, latitude 61.250000° (WGS84)')).toBeTruthy();
    expect(services.picks).toEqual(['Home']);
    expect(document.activeElement, 'the focus back on the button').toBe(field('Home').getByRole('button', { name: 'Pick on map' }));
    cleanup();

    show(STORED, positions({ map: createFakeMapView(), pick: null }));
    await mapButtons();
    fireEvent.click(field('Home').getByRole('button', { name: 'Pick on map' }));
    await waitFor(() => { expect(document.activeElement).toBe(field('Home').getByRole('button', { name: 'Pick on map' })); });
    expect(field('Home').getByText('Longitude 15.000000°, latitude 62.000000° (WGS84)')).toBeTruthy();
  });

  it('are off, and say why, before any workspace has been shown since the start', async () => {
    show(STORED, positions({ map: createFakeMapView(), seen: false }));
    await mapButtons();
    for (const name of ['Map centre', 'Selected object', 'Pick on map']) {
      expect(field('Home').getByRole<HTMLButtonElement>('button', { name }).disabled, name).toBe(true);
    }
    expect(field('Home').getByText(/^No workspace has been shown since the start/)).toBeTruthy();
  });
});

describe('the position field\'s height (ADR-0075 point 4)', () => {
  it('fills the terrain\'s height for a new position while "Height from the terrain" is on, which a typed height turns off', async () => {
    const heights = createFakeHeightService((p) => (p[1] > 63 ? 412.5 : null));
    const saves = show(STORED, positions({ heights }));
    await screen.findByRole('textbox', { name: 'Home' });
    const terrain = field('Home').getByRole<HTMLInputElement>('checkbox', { name: 'Height from the terrain' });
    await waitFor(() => { expect(terrain.checked, 'on at the opening where the service is (A4)').toBe(true); });
    expect(field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' }).value, 'the stored height, not replaced at the opening').toBe('120');

    type('Home', '14.636812, 63.179202');
    await waitFor(() => { expect(field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' }).value).toBe('412.5'); });

    fireEvent.change(field('Home').getByRole('textbox', { name: 'Height' }), { target: { value: '400' } });
    expect(terrain.checked, 'a typed height turns it off').toBe(false);
    await save();
    await waitFor(() => { expect(saves).toEqual([{ home: { longitude: 14.636812, latitude: 63.179202, height: 400 } }]); });

    fireEvent.click(terrain); // on again: the terrain's height for the position there is
    await waitFor(() => { expect(field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' }).value).toBe('412.5'); });
  });

  it('keeps a height as it is typed, key by key, a decimal point and all (the review\'s finding 1)', async () => {
    const saves = show(STORED, positions({}));
    await screen.findByRole('textbox', { name: 'Home' });
    const height = () => field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' });
    let text = '';
    for (const key of ['4', '0', '0', '.', '5']) {
      text += key;
      fireEvent.change(height(), { target: { value: text } });
      expect(height().value, `after "${text}"`).toBe(text);
    }
    await save();
    await waitFor(() => { expect(saves).toEqual([{ home: { longitude: 15, latitude: 62, height: 400.5 } }]); });
  });

  it('leaves a position alone that a later one overtook while the terrain was asked (the review\'s finding 2)', async () => {
    const map = createFakeMapView();
    map.setViewport({ ...map.viewport, center: [16.5, 61.25] });
    let first: ((h: readonly (number | null)[]) => void) | null = null;
    let calls = 0;
    const heights: HeightService = {
      heightAt: () => {
        calls += 1;
        // the first lookup hangs until released; later ones answer at once
        return calls === 1 ? new Promise((resolve) => { first = resolve; }) : Promise.resolve([300]);
      },
    };
    const saves = show(STORED, positions({ heights, map }));
    await within(await screen.findByRole('group', { name: 'Home' })).findByRole('button', { name: 'Map centre' });
    await waitFor(() => { expect(field('Home').getByRole<HTMLInputElement>('checkbox', { name: 'Height from the terrain' }).checked).toBe(true); });
    type('Home', '14.636812, 63.179202'); // its lookup hangs
    fireEvent.click(field('Home').getByRole('button', { name: 'Map centre' })); // overtakes it
    expect(await field('Home').findByText('Longitude 16.500000°, latitude 61.250000° (WGS84)')).toBeTruthy();
    act(() => { first?.([999]); }); // the overtaken lookup answers late
    await act(async () => { await Promise.resolve(); });
    expect(field('Home').getByText('Longitude 16.500000°, latitude 61.250000° (WGS84)'), 'not undone by the late answer').toBeTruthy();
    expect(field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' }).value).toBe('300');
    await save();
    await waitFor(() => { expect(saves).toEqual([{ home: { longitude: 16.5, latitude: 61.25, height: 300 } }]); });
  });

  it('keeps a typed position in the box, not lost, when the terrain check box overtook its lookup (the review\'s finding 2)', async () => {
    let first: ((h: readonly (number | null)[]) => void) | null = null;
    let calls = 0;
    const heights: HeightService = {
      heightAt: () => {
        calls += 1;
        return calls === 1 ? new Promise((resolve) => { first = resolve; }) : Promise.resolve([300]);
      },
    };
    show(STORED, positions({ heights }));
    await screen.findByRole('textbox', { name: 'Home' });
    const terrain = () => field('Home').getByRole<HTMLInputElement>('checkbox', { name: 'Height from the terrain' });
    await waitFor(() => { expect(terrain().checked).toBe(true); });
    type('Home', '14.636812, 63.179202'); // its lookup hangs
    fireEvent.click(terrain()); // off
    fireEvent.click(terrain()); // on again: the height for the stored position, which overtakes the lookup
    await waitFor(() => { expect(field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' }).value).toBe('300'); });
    act(() => { first?.([999]); });
    await act(async () => { await Promise.resolve(); });
    expect(box('Home').value, 'the typed text stays, to be read again').toBe('14.636812, 63.179202');
    expect(field('Home').getByText('Longitude 15.000000°, latitude 62.000000° (WGS84)'), 'nothing written for it').toBeTruthy();
    fireEvent.keyDown(box('Home'), { key: 'Enter' }); // read again
    expect(await field('Home').findByText('Longitude 14.636812°, latitude 63.179202° (WGS84)')).toBeTruthy();
  });

  it('clears an older "no height here" when a tick of "Height from the terrain" gets a height (the UDA\'s finding)', async () => {
    const heights = createFakeHeightService((p) => (p[1] > 63 ? 412.5 : null));
    show(STORED, positions({ heights }));
    await screen.findByRole('textbox', { name: 'Home' });
    const terrain = field('Home').getByRole<HTMLInputElement>('checkbox', { name: 'Height from the terrain' });
    await waitFor(() => { expect(terrain.checked).toBe(true); });
    type('Home', '15, 62'); // no terrain there
    expect(await field('Home').findByText(/^The terrain has no height here/)).toBeTruthy();
    fireEvent.click(terrain); // off
    type('Home', '14.636812, 63.179202'); // the terrain has data here; the height is kept while it is off
    expect(await field('Home').findByText('Longitude 14.636812°, latitude 63.179202° (WGS84)')).toBeTruthy();
    fireEvent.click(terrain); // on: the terrain's height
    await waitFor(() => { expect(field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' }).value).toBe('412.5'); });
    expect(field('Home').queryByText(/^The terrain has no height here/), 'the older note is gone').toBeNull();
  });

  it('keeps the height and says so where the terrain has no data; without the service the box is typed and says why', async () => {
    show(STORED, positions({ heights: createFakeHeightService(() => null) }));
    await screen.findByRole('textbox', { name: 'Home' });
    // the terrain service comes a moment after the form: a position typed before it is in is written without a lookup,
    // and the note never comes (the MCA's flaky run, 2026-12-21); the box is ticked once it is in
    await waitFor(() => { expect(field('Home').getByRole<HTMLInputElement>('checkbox', { name: 'Height from the terrain' }).checked).toBe(true); });
    type('Home', '14.636812, 63.179202');
    expect(await field('Home').findByText('The terrain has no height here: the height is kept; type it if it is wrong.')).toBeTruthy();
    expect(field('Home').getByRole<HTMLInputElement>('textbox', { name: 'Height' }).value).toBe('120');
    cleanup();

    show(STORED, positions({}));
    await screen.findByRole('textbox', { name: 'Home' });
    await waitFor(() => { expect(field('Home').getByRole<HTMLInputElement>('checkbox', { name: 'Height from the terrain' }).disabled).toBe(true); });
    // found, not got: the box is disabled also while the service is still asked, and the text comes once it is known to be missing
    expect(await field('Home').findByText(/^No terrain heights here/)).toBeTruthy();
    expect(field('Start centre').queryByRole('textbox', { name: 'Height' }), 'the array of two has no height').toBeNull();
  });
});
