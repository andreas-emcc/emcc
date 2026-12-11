// The web part (brief functions 9, 11 and 12; criteria 1, 14 and 15): the manifest, the Cameras panel in
// Simulation, its list and form with the Output, the server's messages at the field, and the object
// action New camera.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MAP_VIEW, VIEW_WORKSPACE } from '@emc2/plugin-sdk';
import { checkLookCss, createFakeContext, createFakeMapView, createFakeUser } from '@emc2/plugin-sdk/testing';
import manifest from '../../plugin.json' with { type: 'json' };
import pkg from '../package.json' with { type: 'json' };
import plugin, { EDIT, RUN, SIMULATION, VIEW } from '../src/index.tsx';
import type { CameraInfo, OutputInfo, Settings } from '../src/cameras.ts';
import { FOOTPRINTS_EVERY_MS } from '../src/fieldOfView.ts';
import type { FootprintInfo } from '../src/fieldOfView.ts';
import { NO_CAMERAS_HINT, PLATFORM_MISSING_HINT, SELECT_TRACK_HINT } from '../src/CamerasPanel.tsx';
import { SCENARIO } from '../src/scenario.ts';
import type { Layer, MapObject } from '@emc2/plugin-sdk';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

const PLATFORM = '0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b57';
const OTHER = '0193a1f2-7c4e-7d10-9a3b-2f6e8c1d4b58';

const SETTINGS: Settings = {
  mode: 'fixed', point: null, pointHeight: 0, target: null, azimuth: 0, depression: 30, sectorStart: 315, sectorEnd: 45, sweepRate: 10,
  horizontalFov: 20, frameSize: '1280x720', frameRate: 25, height: 1000, mission: '', output: null,
  sway: false, swayAmplitude: 0.3, swayMinFrequency: 0.5, swayMaxFrequency: 3, swayJoltsPerMinute: 2, swayJoltStrength: 0.5, swayJoltDecay: 0.5,
  swaySeed: 1,
  overlay: false,
  models: false,
  modelSoftness: 1,
};

function camera(id: string, patch: Partial<CameraInfo> = {}): CameraInfo {
  return {
    id, platform: PLATFORM, platformName: 'Hawk 1', platformPosition: [17.3, 62.4], targetName: null, state: 'stopped', running: false, settings: SETTINGS, poses: 0,
    targetGone: false, output: null, outputName: null, outputMissing: false, sent: 0, notSent: null,
    outputState: null, outputDetail: null, commanded: false, ...patch,
  };
}

interface Call {
  readonly method: string;
  readonly path: string;
  readonly body: unknown;
}

/**
 * The plugin's server part, scripted: GET /cameras gives `cameras` and `outputs`, GET /footprints
 * `footprints` (M10's V4); each POST answers from `posts` by path, else 200 with the camera; a GET
 * scripted in `posts` as `GET <path>` answers from there (V5's export).
 */
function fakeServer(
  base: string,
  cameras: CameraInfo[],
  posts: Readonly<Record<string, { readonly status: number; readonly body: unknown }>> = {},
  outputs: OutputInfo[] = [],
  footprints: readonly FootprintInfo[] = [],
) {
  const calls: Call[] = [];
  vi.stubGlobal('fetch', vi.fn((url: string, init?: RequestInit) => {
    const path = url.slice(base.length);
    const method = init?.method ?? 'GET';
    const body: unknown = typeof init?.body === 'string' ? JSON.parse(init.body) : null;
    calls.push({ method, path, body });
    const answer =
      method === 'GET'
        ? (posts[`GET ${path}`] ?? { status: 200, body: path === 'footprints' ? { footprints } : { cameras, outputs, max: 50 } })
        : (posts[path] ?? { status: 200, body: cameras[0] ?? {} });
    return Promise.resolve(new Response(JSON.stringify(answer.body), { status: answer.status, headers: { 'Content-Type': 'application/json' } }));
  }));
  return calls;
}

async function activated(permissions: readonly string[] = [VIEW, EDIT, RUN]) {
  const ctx = createFakeContext({ pluginId: manifest.id, provides: manifest.provides, user: createFakeUser({ permissions }) });
  const map = createFakeMapView({ pluginId: manifest.id });
  ctx.provideAs(MAP_VIEW, map);
  await plugin.activate(ctx);
  return { ctx, map };
}

async function shown(permissions?: readonly string[]) {
  const rig = await activated(permissions);
  const Panel = rig.ctx.addedPanels[0]?.panel.component;
  if (Panel === undefined) throw new Error('no panel');
  render(<Panel />);
  await screen.findByRole('list', { name: 'Cameras' });
  return rig;
}

async function openForm(name = 'Hawk 1') {
  fireEvent.click(within(screen.getByRole('listitem', { name })).getAllByRole('button')[0] as HTMLElement);
  return screen.findByRole('form', { name: `Camera on ${name}` });
}

describe('the manifest and the package (criterion 1)', () => {
  it('names the plugin, its three permissions, its CSS, and nothing of a link', () => {
    expect(manifest.id).toBe('uav-simulation');
    expect(pkg.name).toBe(`@emc2/plugin-${manifest.id}`);
    expect(manifest.permissions).toEqual([VIEW, EDIT, RUN]);
    expect(manifest.web.css).toEqual([`${manifest.id}.css`]);
    for (const key of ['connections', 'internet', 'compute', 'dataTypes', 'channels', 'settings']) {
      expect(Object.keys(manifest)).not.toContain(key);
    }
    // M11, function 26: one channel kind of its own, which its own channel takes; still no link.
    expect(manifest.channelKinds.map((k) => k.name)).toEqual(['camera-control']);
  });

  it('keeps its CSS to the shell tokens and its own classes', () => {
    const css = readFileSync(join(import.meta.dirname, '../src/uav-simulation.css'), 'utf8');
    expect(checkLookCss(css, { pluginId: manifest.id })).toEqual([]);
  });
});

describe('the panel and the action (criteria 14 and 15)', () => {
  it('adds the Cameras panel and New camera in Simulation only, New camera for edit', async () => {
    fakeServer('', []);
    const { ctx } = await activated();
    expect(ctx.addedPanels.map((p) => [p.panel.id, p.panel.defaultPane, p.panel.workspaces])).toEqual([['cameras', 'right', [SIMULATION]]]);
    const action = ctx.objectActions.find((a) => a.id === 'new-camera');
    expect(action?.workspaces).toEqual([SIMULATION]);
    expect(action?.permission).toBe(EDIT);
    expect(action?.multiple).toBe(false);
    expect(action?.appliesTo.types).toEqual(['core.symbol']);
  });

  it('adds nothing without view', async () => {
    const { ctx } = await activated([EDIT, RUN]);
    expect(ctx.addedPanels).toEqual([]);
    expect(ctx.objectActions).toEqual([]);
  });

  it('lists each camera by its platform with its state and mode, Start for run', async () => {
    const { ctx } = await activated();
    fakeServer(ctx.serverBase, [camera('c1'), camera('c2', { platformName: null, state: 'running', running: true, settings: { ...SETTINGS, mode: 'sweep' } })]);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    const first = await screen.findByRole('listitem', { name: 'Hawk 1' });
    expect(first.textContent).toContain('Stopped');
    expect(first.textContent).toContain('Fixed angles');
    expect(within(first).getByRole('button', { name: 'Start' })).toBeDefined();
    const second = screen.getByRole('listitem', { name: '(no name)' });
    expect(second.textContent).toContain('Running');
    expect(second.textContent).toContain('Sweep');
    expect(within(second).getByRole('button', { name: 'Stop' })).toBeDefined();
  });

  it('offers no Start while the platform is gone', async () => {
    const { ctx } = await activated();
    fakeServer(ctx.serverBase, [camera('c1', { state: 'platformGone' })]);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    const row = await screen.findByRole('listitem', { name: 'Hawk 1' });
    expect(row.textContent).toContain('Platform gone');
    expect(within(row).getByRole<HTMLButtonElement>('button', { name: 'Start' }).disabled).toBe(true);
  });

  it('shows no Start without run, and a read-only form without edit', async () => {
    const { ctx } = await activated([VIEW]);
    fakeServer(ctx.serverBase, [camera('c1')]);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    const row = await screen.findByRole('listitem', { name: 'Hawk 1' });
    expect(within(row).queryByRole('button', { name: 'Start' })).toBeNull();
    const form = await openForm();
    expect(within(form).queryByRole('button', { name: 'Save' })).toBeNull();
    expect(within(form).queryByRole('button', { name: 'Remove' })).toBeNull();
    expect(within(form).getByLabelText<HTMLInputElement>('Azimuth (°)').readOnly).toBe(true);
    expect(screen.getByText('You may look at the cameras, not change them')).toBeDefined();
  });

  it("shows only the chosen mode's fields", async () => {
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [camera('c1')]);
    await shown();
    const form = await openForm();
    expect(within(form).queryByLabelText('Azimuth (°)')).not.toBeNull();
    expect(within(form).queryByLabelText('Sector start (°)')).toBeNull();
    fireEvent.change(within(form).getByLabelText('Pointing mode'), { target: { value: 'sweep' } });
    expect(within(form).queryByLabelText('Azimuth (°)')).toBeNull();
    expect(within(form).queryByLabelText('Sector start (°)')).not.toBeNull();
    expect(within(form).queryByLabelText('Sweep rate (°/s)')).not.toBeNull();
    fireEvent.change(within(form).getByLabelText('Pointing mode'), { target: { value: 'trackPoint' } });
    expect(within(form).queryByLabelText('Longitude (°)')).not.toBeNull();
    expect(within(form).queryByLabelText('Depression (°)')).toBeNull();
    fireEvent.change(within(form).getByLabelText('Pointing mode'), { target: { value: 'trackObject' } });
    // M11 V3, V4 (function 34): two buttons with the visible text Use selection, each with a name of its own.
    expect(within(form).getByRole('button', { name: 'Use selection as the platform' }).textContent).toBe('Use selection');
    expect(within(form).getByRole('button', { name: 'Use selection as the target' }).textContent).toBe('Use selection');
    expect(within(form).queryAllByRole('button', { name: 'Use selection' })).toHaveLength(0);
  });

  it("fills Track a point's point with the platform's position when the mode is chosen (section 5)", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')], { 'cameras/c1': { status: 200, body: camera('c1') } });
    await shown();
    const form = await openForm();
    fireEvent.change(within(form).getByLabelText('Pointing mode'), { target: { value: 'trackPoint' } });
    // Longitude first, latitude ≠ longitude (ADR-0007).
    expect(within(form).getByLabelText<HTMLInputElement>('Longitude (°)').value).toBe('17.3');
    expect(within(form).getByLabelText<HTMLInputElement>('Latitude (°)').value).toBe('62.4');
    // A point the user typed stays when the mode changes and comes back.
    fireEvent.change(within(form).getByLabelText('Longitude (°)'), { target: { value: '17.31' } });
    fireEvent.change(within(form).getByLabelText('Pointing mode'), { target: { value: 'fixed' } });
    fireEvent.change(within(form).getByLabelText('Pointing mode'), { target: { value: 'trackPoint' } });
    expect(within(form).getByLabelText<HTMLInputElement>('Longitude (°)').value).toBe('17.31');
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ mode: 'trackPoint', point: [17.31, 62.4] }); });
  });

  it('leaves the point empty when the platform is gone', async () => {
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [camera('c1', { platformPosition: null, state: 'platformGone' })]);
    await shown();
    const form = await openForm();
    fireEvent.change(within(form).getByLabelText('Pointing mode'), { target: { value: 'trackPoint' } });
    expect(within(form).getByLabelText<HTMLInputElement>('Longitude (°)').value).toBe('');
  });

  it("shows the server's message at the field for a value outside the limits", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')], { 'cameras/c1': { status: 400, body: { error: '0.1° to 120°', field: 'horizontalFov' } } });
    await shown();
    const form = await openForm();
    fireEvent.change(within(form).getByLabelText('Horizontal field of view (°)'), { target: { value: '130' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    expect(await within(form).findByText('0.1° to 120°')).toBeDefined();
    const save = calls.find((c) => c.method === 'POST');
    expect(save?.path).toBe('cameras/c1');
    expect(save?.body).toMatchObject({ mode: 'fixed', horizontalFov: 130, azimuth: 0, depression: 30, frameSize: '1280x720' });
    expect(save?.body).not.toHaveProperty('sectorStart');
    // A new value clears the server's message, which was for the old one.
    fireEvent.change(within(form).getByLabelText('Horizontal field of view (°)'), { target: { value: '40' } });
    expect(within(form).queryByText('0.1° to 120°')).toBeNull();
  });

  it("criterion 26: shows the micro sway's fields only while it is on, and saves them with it", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')]);
    await shown();
    const form = await openForm();
    const box = within(form).getByLabelText<HTMLInputElement>('Micro sway');
    expect(box.checked).toBe(false);
    expect(within(form).queryByLabelText('Sway amplitude (°)')).toBeNull();
    fireEvent.click(box);
    expect(within(form).getByLabelText<HTMLInputElement>('Sway amplitude (°)').value).toBe('0.3');
    for (const label of ['Sway lowest frequency (Hz)', 'Sway highest frequency (Hz)', 'Jolts a minute', 'Jolt strength (°)', 'Jolt decay (s)', 'Sway seed']) {
      expect(within(form).getByLabelText(label)).toBeDefined();
    }
    fireEvent.change(within(form).getByLabelText('Sway amplitude (°)'), { target: { value: '0,8' } });
    fireEvent.change(within(form).getByLabelText('Sway seed'), { target: { value: '42' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => {
      expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({
        sway: true, swayAmplitude: 0.8, swayMinFrequency: 0.5, swayMaxFrequency: 3, swayJoltsPerMinute: 2, swayJoltStrength: 0.5, swayJoltDecay: 0.5, swaySeed: 42,
      });
    });
  });

  it('saves the sway off without its values, which the server keeps', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1', { settings: { ...SETTINGS, sway: true, swayAmplitude: 1.2 } })]);
    await shown();
    const form = await openForm();
    expect(within(form).getByLabelText<HTMLInputElement>('Sway amplitude (°)').value).toBe('1.2');
    fireEvent.click(within(form).getByLabelText('Micro sway'));
    expect(within(form).queryByLabelText('Sway amplitude (°)')).toBeNull();
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ sway: false }); });
    expect(calls.find((c) => c.method === 'POST')?.body).not.toHaveProperty('swayAmplitude');
  });

  it('criterion 26: shows the sway read only without edit', async () => {
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [camera('c1', { settings: { ...SETTINGS, sway: true } })]);
    await shown([VIEW, RUN]);
    const form = await openForm();
    expect(within(form).getByLabelText<HTMLInputElement>('Micro sway').disabled).toBe(true);
    expect(within(form).getByLabelText<HTMLInputElement>('Jolt decay (s)').readOnly).toBe(true);
  });

  it("criterion 22 (CR-0055): the overlay's checkbox is off for a new camera and saves the setting", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')]);
    await shown();
    const form = await openForm();
    const box = within(form).getByLabelText<HTMLInputElement>("Burn the camera's data into the video");
    expect(box.checked).toBe(false);
    expect(box.disabled).toBe(false);
    fireEvent.click(box);
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ overlay: true }); });
  });

  it("criterion 22 (CR-0055): switched off, the overlay saves false; read only without edit", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1', { settings: { ...SETTINGS, overlay: true } })]);
    await shown();
    const form = await openForm();
    const box = within(form).getByLabelText<HTMLInputElement>("Burn the camera's data into the video");
    expect(box.checked).toBe(true);
    fireEvent.click(box);
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ overlay: false }); });
    cleanup();
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [camera('c1', { settings: { ...SETTINGS, overlay: true } })]);
    await shown([VIEW, RUN]);
    const readOnly = within(await openForm()).getByLabelText<HTMLInputElement>("Burn the camera's data into the video");
    expect(readOnly.checked).toBe(true);
    expect(readOnly.disabled).toBe(true);
  });

  it('criterion 44 (CR-0059): the 3D models checkbox is off for a new camera, beside the overlay and the sway, and saves the setting', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')]);
    await shown();
    const form = await openForm();
    const box = within(form).getByLabelText<HTMLInputElement>('Show the simulated tracks as 3D models');
    expect(box.checked).toBe(false);
    expect(box.disabled).toBe(false);
    const labels = within(form).getAllByRole('checkbox').map((c) => c.closest('label')?.textContent ?? '');
    const at = labels.findIndex((l) => l.includes('3D models'));
    expect(labels[at - 1]).toContain("Burn the camera's data into the video");
    expect(labels[at + 1]).toContain('Micro sway');
    fireEvent.click(box);
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ models: true }); });
  });

  it('criterion 44 (CR-0059): switched off, the 3D models save false; read only without edit', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1', { settings: { ...SETTINGS, models: true } })]);
    await shown();
    const form = await openForm();
    const box = within(form).getByLabelText<HTMLInputElement>('Show the simulated tracks as 3D models');
    expect(box.checked).toBe(true);
    fireEvent.click(box);
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ models: false }); });
    cleanup();
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [camera('c1', { settings: { ...SETTINGS, models: true } })]);
    await shown([VIEW, RUN]);
    const readOnly = within(await openForm()).getByLabelText<HTMLInputElement>('Show the simulated tracks as 3D models');
    expect(readOnly.checked).toBe(true);
    expect(readOnly.disabled).toBe(true);
  });

  it('criterion 45 (AKT A): "Model softness" shows only while the 3D models are on, right after their checkbox, Light by default, and saves its value', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')]);
    await shown();
    const form = await openForm();
    expect(within(form).queryByLabelText('Model softness')).toBeNull();
    fireEvent.click(within(form).getByLabelText('Show the simulated tracks as 3D models'));
    const select = within(form).getByLabelText<HTMLSelectElement>('Model softness');
    expect(select.value).toBe('1');
    expect([...select.options].map((o) => [o.value, o.text])).toEqual([['0', 'Off'], ['1', 'Light'], ['2', 'Medium'], ['3', 'Strong']]);
    const fields = [...form.querySelectorAll('input, select')];
    const box = within(form).getByLabelText('Show the simulated tracks as 3D models');
    expect(fields[fields.indexOf(box) + 1]).toBe(select);
    fireEvent.change(select, { target: { value: '3' } });
    fireEvent.click(box);
    expect(within(form).queryByLabelText('Model softness')).toBeNull();
    fireEvent.click(box);
    expect(within(form).getByLabelText<HTMLSelectElement>('Model softness').value).toBe('3');
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ models: true, modelSoftness: 3 }); });
  });

  it('criterion 45 (AKT A): a camera with the 3D models on shows its softness; read only without edit', async () => {
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [camera('c1', { settings: { ...SETTINGS, models: true, modelSoftness: 2 } })]);
    await shown([VIEW, RUN]);
    const select = within(await openForm()).getByLabelText<HTMLSelectElement>('Model softness');
    expect(select.value).toBe('2');
    expect(select.disabled).toBe(true);
  });

  it('criterion 54 (M11): "Controlled" is in the mode list, with no fields of its own; Fixed angles’ azimuth and depression are shown greyed', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1', { settings: { ...SETTINGS, azimuth: 15, depression: 25 } })]);
    await shown();
    const form = await openForm();
    const mode = within(form).getByLabelText<HTMLSelectElement>('Pointing mode');
    expect([...mode.options].map((o) => o.text)).toEqual(['Track a point', 'Track an object', 'Fixed angles', 'Sweep', 'Controlled']);
    fireEvent.change(mode, { target: { value: 'controlled' } });
    const azimuth = within(form).getByLabelText<HTMLInputElement>('Azimuth (°)');
    const depression = within(form).getByLabelText<HTMLInputElement>('Depression (°)');
    expect([azimuth.value, depression.value]).toEqual(['15', '25']);
    expect(azimuth.disabled && depression.disabled).toBe(true);
    expect(within(form).queryByLabelText('Sector start (°)')).toBeNull();
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ mode: 'controlled' }); });
    const body = calls.find((c) => c.method === 'POST')?.body as Record<string, unknown>;
    expect(body).not.toHaveProperty('azimuth');
    expect(body).not.toHaveProperty('depression');
  });

  it('function 30 (M11): the row says Controlled (no commands yet) until a command comes, then Controlled', async () => {
    const controlled = { ...SETTINGS, mode: 'controlled' as const };
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [
      camera('c1', { settings: controlled }),
      camera('c2', { platformName: 'Hawk 2', settings: controlled, commanded: true }),
    ]);
    await shown();
    expect(await screen.findByText(/^Controlled \(no commands yet\) · /)).toBeDefined();
    expect(screen.getByText(/^Controlled · /)).toBeDefined();
  });

  it('asks before Remove, naming the camera', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')], { 'cameras/c1/remove': { status: 200, body: { cameras: [] } } });
    await shown();
    const form = await openForm();
    fireEvent.click(within(form).getByRole('button', { name: 'Remove' }));
    expect(await screen.findByText(/Remove the camera on Hawk 1\?/)).toBeDefined();
    expect(calls.some((c) => c.path === 'cameras/c1/remove')).toBe(false);
    const removes = screen.getAllByRole('button', { name: 'Remove' });
    fireEvent.click(removes[removes.length - 1] as HTMLElement);
    await vi.waitFor(() => {
      expect(calls.some((c) => c.path === 'cameras/c1/remove')).toBe(true);
    });
  });

  it('New camera makes a camera on the track, shows the panel and opens its form', async () => {
    const { ctx } = await activated();
    const calls = fakeServer(ctx.serverBase, [camera('c1')]);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    await screen.findByRole('list', { name: 'Cameras' });
    await act(async () => {
      void ctx.objectActions.find((a) => a.id === 'new-camera')?.run([PLATFORM]);
      await Promise.resolve();
    });
    expect(ctx.addedPanels[0]?.shown).toBe(1);
    await screen.findByRole('form', { name: 'Camera on Hawk 1' });
    expect(calls.find((c) => c.method === 'POST')).toEqual({ method: 'POST', path: 'cameras', body: { platform: PLATFORM } });
  });

  it("New camera on a track that has one opens that one (U2); a refused one tells why", async () => {
    const { ctx } = await activated();
    fakeServer(ctx.serverBase, [camera('c1')], { cameras: { status: 409, body: { error: 'the track already has a camera', field: 'platform', camera: 'c1' } } });
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    await screen.findByRole('list', { name: 'Cameras' });
    await act(async () => {
      void ctx.objectActions.find((a) => a.id === 'new-camera')?.run([PLATFORM]);
      await Promise.resolve();
    });
    await screen.findByRole('form', { name: 'Camera on Hawk 1' });
    expect(ctx.notifications).toEqual([]);
    cleanup();
    vi.unstubAllGlobals();
    fakeServer(ctx.serverBase, [], { cameras: { status: 404, body: { error: 'not a symbol in the Simulation workspace', field: 'platform' } } });
    await act(async () => {
      void ctx.objectActions.find((a) => a.id === 'new-camera')?.run([OTHER]);
      await new Promise((r) => setTimeout(r, 0));
    });
    await vi.waitFor(() => {
      expect(ctx.notifications.at(-1)).toEqual({ severity: 'warning', message: 'not a symbol in the Simulation workspace' });
    });
  });
});

// The Simulation's layers and tracks, as the live picture and the server's lookup give them (V1, V5).
const LABEL = { policyIdentifier: { name: 'NATO' }, classification: 'UNCLASSIFIED' };
const META = { created: { at: '2026-11-24T08:00:00.000Z', by: { plugin: 'test' } }, modified: { at: '2026-11-24T08:00:00.000Z', by: { plugin: 'test' } } };
const SIM_LAYER = '0193a1f2-7c4e-7d10-9a3b-00000000000a';
const VIEW_LAYER = '0193a1f2-7c4e-7d10-9a3b-00000000000b';
const NEW_TRACK = '0193a1f2-7c4e-7d10-9a3b-000000000001';
const VIEW_SHIP = '0193a1f2-7c4e-7d10-9a3b-000000000009';

function layer(id: string, workspace?: string): Layer {
  return { id, version: 1, meta: META, name: 'Layer', drawOrder: 0, visible: true, label: LABEL, ...(workspace === undefined ? {} : { workspace }) };
}

function symbol(id: string, layerId: string, name: string): MapObject {
  return {
    id, version: 1, meta: META, type: 'core.symbol', dataType: 'core.general', dataSource: 'manual', layerId, label: LABEL,
    geometry: { type: 'Point', coordinates: [17.3, 62.4] }, symbol: { standard: 'APP-6D', sidc: '10031000001211000000' }, properties: { name },
  };
}

/** Lets the selection's lookup by id answer. */
async function settle() {
  await act(async () => {
    await new Promise((r) => setTimeout(r, 0));
  });
}

describe("M10's V1: the panel's New camera, Select on map, and no silent refusal (functions 15 to 17)", () => {
  it("criterion 27: New camera at the list's head is off with none, two or a View object, saying why; on one Simulation track it makes a camera; on a track with a camera it opens that one", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')]);
    const { ctx, map } = await shown();
    ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION), layer(VIEW_LAYER)] });
    ctx.setServerObjects([symbol(PLATFORM, SIM_LAYER, 'Hawk 1'), symbol(NEW_TRACK, SIM_LAYER, 'Hawk 2'), symbol(VIEW_SHIP, VIEW_LAYER, 'Ship')]);
    const button = screen.getByRole<HTMLButtonElement>('button', { name: 'New camera' });
    expect(button.disabled).toBe(true);
    expect(button.title).toBe(SELECT_TRACK_HINT);
    for (const selection of [[NEW_TRACK, PLATFORM], [VIEW_SHIP]]) {
      act(() => { map.selection.set(selection); });
      await settle();
      expect(button.disabled).toBe(true);
      expect(button.title).toBe(SELECT_TRACK_HINT);
    }
    act(() => { map.selection.set([NEW_TRACK]); });
    await waitFor(() => { expect(button.disabled).toBe(false); });
    expect(button.title).toBe('Make a camera on Hawk 2');
    fireEvent.click(button);
    await waitFor(() => { expect(calls.filter((c) => c.method === 'POST')).toEqual([{ method: 'POST', path: 'cameras', body: { platform: NEW_TRACK } }]); });
    act(() => { map.selection.set([PLATFORM]); });
    await waitFor(() => { expect(button.title).toBe('Open the camera on Hawk 1'); });
    fireEvent.click(button);
    await screen.findByRole('form', { name: 'Camera on Hawk 1' });
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
  });

  it('criterion 27: a refused New camera says why at the top; without edit there is no New camera', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [camera('c1')], { cameras: { status: 404, body: { error: 'not a symbol in the Simulation workspace', field: 'platform' } } });
    const { ctx, map } = await shown();
    ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)] });
    ctx.setServerObjects([symbol(NEW_TRACK, SIM_LAYER, 'Hawk 2')]);
    act(() => { map.selection.set([NEW_TRACK]); });
    const button = screen.getByRole<HTMLButtonElement>('button', { name: 'New camera' });
    await waitFor(() => { expect(button.disabled).toBe(false); });
    fireEvent.click(button);
    await screen.findByText('not a symbol in the Simulation workspace');
    cleanup();
    await shown([VIEW, RUN]);
    expect(screen.queryByRole('button', { name: 'New camera' })).toBeNull();
  });

  it('criterion 29 (function 17): a refused Save at a field the form does not show says why at the top of the form', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [camera('c1', { state: 'targetGone' })], { 'cameras/c1': { status: 400, body: { error: 'not a symbol in the Simulation workspace', field: 'target' } } });
    await shown();
    const form = await openForm();
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await within(form).findByText('not a symbol in the Simulation workspace');
  });

  it('function 17: a refused Start with no form open says why at the top', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [camera('c1')], { 'cameras/c1/start': { status: 409, body: { error: 'the target is not in the Simulation workspace', field: 'target' } } });
    await shown();
    fireEvent.click(within(screen.getByRole('listitem', { name: 'Hawk 1' })).getByRole('button', { name: 'Start' }));
    await screen.findByText('the target is not in the Simulation workspace');
  });

  it('criterion 28: Select on map fills the longitude and latitude from a click, unsaved until Save; Escape and a right-click leave them', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const trackPoint: Settings = { ...SETTINGS, mode: 'trackPoint', point: [17.3, 62.4] };
    const calls = fakeServer(base, [camera('c1', { settings: trackPoint })]);
    const { map } = await shown();
    const form = await openForm();
    const lon = within(form).getByLabelText<HTMLInputElement>('Longitude (°)');
    const lat = within(form).getByLabelText<HTMLInputElement>('Latitude (°)');
    fireEvent.click(within(form).getByRole('button', { name: 'Select on map' }));
    expect(map.runningInteraction).toBe('pickPoint');
    // Longitude first, latitude ≠ longitude (ADR-0007), to 6 decimals.
    act(() => { map.completeInteraction([17.312345678, 62.391234567]); });
    await waitFor(() => { expect(lon.value).toBe('17.312346'); });
    expect(lat.value).toBe('62.391235');
    expect(calls.filter((c) => c.method === 'POST')).toEqual([]);
    fireEvent.click(within(form).getByRole('button', { name: 'Select on map' }));
    act(() => { map.rightClick(); });
    await within(form).findByRole('button', { name: 'Select on map' });
    fireEvent.click(within(form).getByRole('button', { name: 'Select on map' }));
    act(() => { map.completeInteraction(null); }); // Escape
    await within(form).findByRole('button', { name: 'Select on map' });
    expect([lon.value, lat.value]).toEqual(['17.312346', '62.391235']);
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ mode: 'trackPoint', point: [17.312346, 62.391235] }); });
  });

  it('criterion 28: without a map view, or without edit, Select on map is not shown', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [camera('c1', { settings: { ...SETTINGS, mode: 'trackPoint', point: [17.3, 62.4] } })]);
    const ctx = createFakeContext({ pluginId: manifest.id, user: createFakeUser({ permissions: [VIEW, EDIT, RUN] }) });
    await plugin.activate(ctx);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    await screen.findByRole('list', { name: 'Cameras' });
    let form = await openForm();
    expect(within(form).queryByRole('button', { name: 'Select on map' })).toBeNull();
    cleanup();
    await shown([VIEW, RUN]);
    form = await openForm();
    expect(within(form).queryByRole('button', { name: 'Select on map' })).toBeNull();
  });
});

describe('the output (function 9; C1 to C6)', () => {
  const NORTH: OutputInfo = { id: 'fmv/out-a', name: 'UAV North (out)', camera: null, state: 'ready', detail: '' };
  const SOUTH: OutputInfo = { id: 'fmv/out-b', name: 'UAV South (out)', camera: 'c2', state: 'ready', detail: '' };

  it('offers None and the outputs on offer, one another camera chose as taken, and saves the choice', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1'), camera('c2', { platformName: 'Hawk 2', output: 'fmv/out-b', outputName: 'UAV South (out)', settings: { ...SETTINGS, output: 'fmv/out-b' } })], {}, [NORTH, SOUTH]);
    await shown();
    expect(screen.getByRole('listitem', { name: 'Hawk 1' }).textContent).toContain('No output');
    expect(screen.getByRole('listitem', { name: 'Hawk 2' }).textContent).toContain('UAV South (out)');
    const form = await openForm();
    const select = within(form).getByLabelText<HTMLSelectElement>('Output');
    expect([...select.options].map((o) => [o.value, o.text, o.disabled])).toEqual([
      ['', 'None', false],
      ['fmv/out-a', 'UAV North (out)', false],
      ['fmv/out-b', 'UAV South (out) (used by Hawk 2)', true],
    ]);
    fireEvent.change(select, { target: { value: 'fmv/out-a' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await vi.waitFor(() => {
      expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ output: 'fmv/out-a' });
    });
  });

  it('keeps a missing output, shown as missing, and saves it unchanged', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const missing = camera('c1', { state: 'outputMissing', running: true, output: 'fmv/out-a', outputName: 'UAV North (out)', outputMissing: true, settings: { ...SETTINGS, output: 'fmv/out-a' } });
    const calls = fakeServer(base, [missing]);
    await shown();
    const row = screen.getByRole('listitem', { name: 'Hawk 1' });
    expect(row.textContent).toContain('Output missing');
    expect(row.textContent).toContain('UAV North (out) (missing)');
    const form = await openForm();
    const select = within(form).getByLabelText<HTMLSelectElement>('Output');
    expect(select.value).toBe('fmv/out-a');
    expect(select.selectedOptions[0]?.text).toBe('UAV North (out) (missing)');
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await vi.waitFor(() => {
      expect(calls.find((c) => c.method === 'POST')?.body).toMatchObject({ output: 'fmv/out-a' });
    });
  });

  it("shows the server's refusal at the Output, though it names the other camera (U10)", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [camera('c1')], { 'cameras/c1': { status: 409, body: { error: 'the output is used by another camera', field: 'output', camera: 'c2' } } }, [NORTH]);
    await shown();
    const form = await openForm();
    fireEvent.change(within(form).getByLabelText('Output'), { target: { value: 'fmv/out-a' } });
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    expect(await within(form).findByText('the output is used by another camera')).toBeDefined();
    fireEvent.change(within(form).getByLabelText('Output'), { target: { value: '' } });
    expect(within(form).queryByText('the output is used by another camera')).toBeNull();
  });

  it('says why a pose was not sent, and that no output takes poses', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const reason = "the platform's height, 25000 m, is outside −1 000 to 20 000 m";
    fakeServer(base, [camera('c1', { state: 'running', running: true, notSent: reason, sent: 3, poses: 7 })]);
    await shown();
    const form = await openForm();
    expect(within(form).getByText(`Not sent: ${reason}`)).toBeDefined();
    expect(form.textContent).toContain('7 poses · 3 sent');
    expect(within(form).getByText('No output takes camera poses. An admin adds an output link to fmv.')).toBeDefined();
  });
});

describe('what the link says back (function 9, part U)', () => {
  const OUT = { output: 'fmv/out-a', outputName: 'UAV North (out)', settings: { ...SETTINGS, output: 'fmv/out-a' } };

  it("shows a link that sends nothing in the row, the form and the Output select, with fmv's detail", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const idle: OutputInfo = { id: 'fmv/out-a', name: 'UAV North (out)', camera: 'c1', state: 'notSending', detail: 'No destination' };
    const late: OutputInfo = { id: 'fmv/out-b', name: 'UAV South (out)', camera: null, state: 'degraded', detail: 'Frames late' };
    fakeServer(base, [camera('c1', { ...OUT, state: 'running', running: true, outputState: 'notSending', outputDetail: 'No destination' })], {}, [idle, late]);
    await shown();
    const row = screen.getByRole('listitem', { name: 'Hawk 1' });
    expect(row.textContent).toContain('Running');
    expect(row.textContent).toContain('UAV North (out) (not sending)');
    const form = await openForm();
    expect(within(form).getByText('The output sends nothing: No destination')).toBeDefined();
    const select = within(form).getByLabelText<HTMLSelectElement>('Output');
    expect([...select.options].map((o) => o.text)).toEqual(['None', 'UAV North (out) (not sending)', 'UAV South (out) (degraded)']);
    fireEvent.change(select, { target: { value: 'fmv/out-b' } });
    expect(within(form).queryByText('The output sends nothing: No destination')).toBeNull();
  });

  it('shows a degraded link, and nothing while the link is ready', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [
      camera('c1', { ...OUT, outputState: 'degraded', outputDetail: 'Frames late' }),
      camera('c2', { ...OUT, platformName: 'Hawk 2', outputState: 'ready', outputDetail: '' }),
    ]);
    await shown();
    expect(screen.getByRole('listitem', { name: 'Hawk 1' }).textContent).toContain('UAV North (out) (degraded)');
    expect(screen.getByRole('listitem', { name: 'Hawk 2' }).textContent).toContain('UAV North (out)');
    expect(screen.getByRole('listitem', { name: 'Hawk 2' }).textContent).not.toContain('(degraded)');
    const form = await openForm();
    expect(within(form).getByText('The output is degraded: Frames late')).toBeDefined();
    const other = await openForm('Hawk 2');
    expect(other.textContent).not.toContain('The output');
  });

  it("shows a ready link's detail too, as information, in the form and on the row (fmv's function 33)", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const wms = 'WMS: unknown layer ortho_2024';
    fakeServer(base, [
      camera('c1', { ...OUT, state: 'running', running: true, outputState: 'ready', outputDetail: wms }),
      camera('c2', { ...OUT, platformName: 'Hawk 2', outputState: 'degraded', outputDetail: 'Frames late' }),
    ]);
    await shown();
    const row = screen.getByRole('listitem', { name: 'Hawk 1' });
    expect(row.textContent).toContain('UAV North (out)');
    expect(row.textContent).not.toContain('(degraded)');
    expect(within(row).getByTitle(`The output says: ${wms}`)).toBeDefined();
    const form = await openForm();
    const notice = within(form).getByText(`The output says: ${wms}`);
    expect(notice.getAttribute('role')).toBe('status');
    expect(notice.className).toContain('emc2-notice-info');
    const other = await openForm('Hawk 2');
    expect(within(other).getByText('The output is degraded: Frames late').className).toContain('emc2-notice-warning');
  });
});

describe("M10's V4: the fields of view in Simulation (function 18, criterion 30)", () => {
  // Longitude first, latitude ≠ longitude (ADR-0007); the top left corner and the centre were cut.
  const FOOTPRINT: FootprintInfo = {
    camera: 'c1',
    position: [17.3, 62.45],
    corners: [[17.29, 62.41], [17.31, 62.41], [17.31, 62.39], [17.29, 62.39]],
    cut: [true, false, false, false],
    centre: [17.3, 62.4],
    centreCut: true,
  };
  const RUNNING = camera('c1', { state: 'running', running: true });
  const SIMULATION_INFO = { id: SIMULATION, name: 'Simulation', viewPermission: 'plugin.simulator.view', editPermission: 'plugin.simulator.edit', order: 10 };

  // Each plugin started here polls until it leaves Simulation, so every test sends its own back to View.
  const started: ReturnType<typeof createFakeContext>[] = [];
  afterEach(() => {
    for (const ctx of started.splice(0)) ctx.switchWorkspace(VIEW_WORKSPACE);
  });

  async function inWorkspace(workspace: string) {
    const ctx = createFakeContext({ pluginId: manifest.id, user: createFakeUser({ permissions: [VIEW, EDIT, RUN] }), workspace, workspaces: [SIMULATION_INFO] });
    const map = createFakeMapView({ pluginId: manifest.id });
    ctx.provideAs(MAP_VIEW, map);
    started.push(ctx);
    await plugin.activate(ctx);
    return { ctx, map };
  }

  const reads = (calls: readonly Call[]) => calls.filter((c) => c.path === 'footprints').length;

  it("draws each running camera's footprint, its four edges and its line of sight in U1's violet on a white halo, cut ones dashed, from GET /footprints, also with the panel closed", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [RUNNING], {}, [], [FOOTPRINT]);
    const { ctx, map } = await inWorkspace(SIMULATION);
    await waitFor(() => { expect(map.overlayItems.at(-1)).toHaveLength(11); });
    expect(reads(calls)).toBeGreaterThan(0);
    const items = map.overlayItems.at(-1) ?? [];
    const violet = '#9b00e8';
    expect(items[0]).toEqual({ kind: 'area', rings: [[[17.29, 62.41], [17.31, 62.41], [17.31, 62.39], [17.29, 62.39], [17.29, 62.41]]], style: { fillColor: violet, fillOpacity: 0.15, strokeOpacity: 0 } });
    const style = (i: number) => (items[i]?.kind === 'line' ? items[i].style : undefined);
    // Bottom to top: the fill, the four edges' halos, the four edges, the sight's halo, the sight.
    expect([1, 2, 3, 4].map((i) => style(i))).toEqual(['dash', 'solid', 'solid', 'dash'].map((d) => ({ strokeColor: '#ffffff', strokeWidth: 4, strokeOpacity: 0.9, strokeDash: d })));
    expect([5, 6, 7, 8].map((i) => style(i))).toEqual(['dash', 'solid', 'solid', 'dash'].map((d) => ({ strokeColor: violet, strokeWidth: 2, strokeDash: d }))); // the edges at the cut top left
    expect([1, 5].map((i) => (items[i]?.kind === 'line' ? items[i].positions : null))).toEqual([[[17.29, 62.41], [17.31, 62.41]], [[17.29, 62.41], [17.31, 62.41]]]);
    expect(items[9]).toEqual({ kind: 'line', positions: [[17.3, 62.45], [17.3, 62.4]], style: { strokeColor: '#ffffff', strokeWidth: 3, strokeOpacity: 0.9, strokeDash: 'dash' } });
    expect(items[10]).toEqual({ kind: 'line', positions: [[17.3, 62.45], [17.3, 62.4]], style: { strokeColor: violet, strokeWidth: 1, strokeDash: 'dash' } });
    expect(map.overlayProblems.at(-1)).toBeNull();
    // Fixed in every look and theme: a new accent changes nothing.
    const drawn = map.overlayItems.length;
    act(() => { ctx.changeTheme({}, { colorAccent: '#123456' }); });
    expect(map.overlayItems).toHaveLength(drawn);
    expect(JSON.stringify(map.overlayItems.at(-1))).not.toContain('#123456');
  });

  it('reads and draws nothing in View, and nothing while no camera runs', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    let calls = fakeServer(base, [RUNNING], {}, [], [FOOTPRINT]);
    const view = await inWorkspace(VIEW_WORKSPACE);
    await new Promise((r) => setTimeout(r, 2 * FOOTPRINTS_EVERY_MS + 100));
    expect(reads(calls)).toBe(0);
    expect(view.map.overlayItems.flat()).toEqual([]);
    // Into Simulation it draws; back to View it clears.
    act(() => { view.map.switchWorkspace(); view.ctx.switchWorkspace(SIMULATION); });
    await waitFor(() => { expect(view.map.overlayItems.at(-1)).toHaveLength(11); });
    act(() => { view.map.switchWorkspace(); view.ctx.switchWorkspace(VIEW_WORKSPACE); });
    expect(view.map.overlayItems.at(-1)).toEqual([]);
    vi.unstubAllGlobals();
    calls = fakeServer(base, [camera('c1')], {}, [], [FOOTPRINT]);
    const stopped = await inWorkspace(SIMULATION);
    await waitFor(() => { expect(calls.some((c) => c.path === 'cameras')).toBe(true); });
    await new Promise((r) => setTimeout(r, 2 * FOOTPRINTS_EVERY_MS + 100));
    expect(reads(calls)).toBe(0);
    expect(stopped.map.overlayItems.flat()).toEqual([]);
  });

  it('"Show fields of view", on by default for every user, clears it and stops reading when off; it is kept in the setup share', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [RUNNING], {}, [], [FOOTPRINT]);
    const ctx = createFakeContext({ pluginId: manifest.id, user: createFakeUser({ permissions: [VIEW] }), workspace: SIMULATION, workspaces: [SIMULATION_INFO] });
    const map = createFakeMapView({ pluginId: manifest.id });
    ctx.provideAs(MAP_VIEW, map);
    started.push(ctx);
    await plugin.activate(ctx);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    const show = await screen.findByRole<HTMLInputElement>('checkbox', { name: 'Show fields of view' });
    expect(show.checked).toBe(true);
    expect(show.disabled).toBe(false);
    await waitFor(() => { expect(map.overlayItems.at(-1)).toHaveLength(11); });
    fireEvent.click(show);
    expect(show.checked).toBe(false);
    expect(map.overlayItems.at(-1)).toEqual([]);
    const before = reads(calls);
    await new Promise((r) => setTimeout(r, 2 * FOOTPRINTS_EVERY_MS + 100));
    expect(reads(calls)).toBe(before);
    expect(ctx.setupShare?.save()).toEqual({ showFieldsOfView: false });
    act(() => { ctx.setupShare?.restore({ showFieldsOfView: true }); });
    expect(show.checked).toBe(true);
    await waitFor(() => { expect(map.overlayItems.at(-1)).toHaveLength(11); });
    act(() => { ctx.setupShare?.restore('not a share'); });
    expect(show.checked).toBe(true);
  });
});

describe("M10's V5: the cameras' file (function 19, criteria 32 and 33)", () => {
  const FILE = { kind: 'uav-simulation.cameras', formatVersion: 1, pluginVersion: '0.1.0', exported: '2026-11-24T10:00:00Z', cameras: [{ settings: SETTINGS }] };
  const NEW_TRACK = '0193a1f2-7c4e-7d10-9a3b-000000000001';
  const SIM_LAYER = '0193a1f2-7c4e-7d10-9a3b-00000000000a';
  // jsdom may lack URL's object URLs; each test that downloads puts its own and the afterEach puts back what was.
  const KEYS = ['createObjectURL', 'revokeObjectURL'] as const;
  const before = new Map(KEYS.map((k) => [k, Object.getOwnPropertyDescriptor(URL, k)]));

  afterEach(() => {
    vi.restoreAllMocks();
    for (const [k, d] of before) {
      if (d === undefined) Reflect.deleteProperty(URL, k);
      else Object.defineProperty(URL, k, d);
    }
  });

  /** The browser's download: the saved file's name and text. */
  function downloads() {
    const files: { name: string; text: Promise<string> }[] = [];
    let blob: Blob | null = null;
    Object.assign(URL, {
      createObjectURL: vi.fn((b: Blob) => {
        blob = b;
        return 'blob:cameras';
      }),
      revokeObjectURL: vi.fn(),
    });
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      if (blob !== null) files.push({ name: this.download, text: blob.text() });
    });
    return files;
  }

  function choose(file: File) {
    fireEvent.change(screen.getByLabelText('Cameras file'), { target: { files: [file] } });
  }

  it('criterion 32: Export saves the server\'s file as uav-simulation-cameras.json; it is off without cameras; without edit there is no Export or Import', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')], { 'GET cameras/export': { status: 200, body: FILE } });
    const files = downloads();
    await shown();
    fireEvent.click(screen.getByRole('button', { name: 'Export' }));
    await waitFor(() => { expect(files).toHaveLength(1); });
    expect(calls.some((c) => c.method === 'GET' && c.path === 'cameras/export')).toBe(true);
    expect(files[0]?.name).toBe('uav-simulation-cameras.json');
    expect(JSON.parse(await (files[0]?.text ?? Promise.resolve('null'))) as unknown).toEqual(FILE);
    cleanup();

    fakeServer(base, []);
    const Empty = (await activated()).ctx.addedPanels[0]?.panel.component;
    if (Empty === undefined) throw new Error('no panel');
    render(<Empty />);
    await screen.findByText(/^No cameras\./);
    const off = screen.getByRole<HTMLButtonElement>('button', { name: 'Export' });
    expect(off.disabled).toBe(true);
    expect(off.title).toBe(NO_CAMERAS_HINT);
    cleanup();

    fakeServer(base, [camera('c1')]);
    await shown([VIEW, RUN]);
    expect(screen.queryByRole('button', { name: 'Export' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Import' })).toBeNull();
  });

  it("criterion 32: a refused export says why at the top and saves nothing", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [camera('c1')], { 'GET cameras/export': { status: 403, body: { error: 'this needs the permission plugin.uav-simulation.edit' } } });
    const files = downloads();
    await shown();
    fireEvent.click(screen.getByRole('button', { name: 'Export' }));
    expect((await screen.findByRole('alert')).textContent).toBe('You may not do this');
    expect(files).toEqual([]);
  });

  it('criterion 33: Import posts the chosen file and shows the report, one line per camera, until Close', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const report = [
      { camera: 'n1', name: 'Hawk 1', missing: [], text: 'Hawk 1: added (platform found by name)' },
      { camera: 'n2', name: 'Owl 3', missing: ['platform'], text: 'Owl 3: added (Platform missing: no track in Simulation has its id, or alone its name)' },
    ];
    const calls = fakeServer(base, [camera('c1')], { 'cameras/import': { status: 200, body: { report } } });
    await shown();
    const chosen = new File([JSON.stringify(FILE)], 'uav-simulation-cameras.json', { type: 'application/json' });
    choose(chosen);
    choose(chosen); // a second choice while the first imports adds nothing
    const list = await screen.findByRole('list', { name: 'Imported cameras' });
    expect(calls.filter((c) => c.method === 'POST')).toEqual([{ method: 'POST', path: 'cameras/import', body: FILE }]);
    expect(within(list).getAllByRole('listitem').map((li) => li.textContent)).toEqual(report.map((r) => r.text));
    expect(screen.getByText('Imported 2 cameras, each stopped:')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Close' }));
    expect(screen.queryByRole('list', { name: 'Imported cameras' })).toBeNull();
  });

  it("criterion 33: a refused file says the server's why at the top; a file that is not JSON or is above 1 MiB is refused before it is posted", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const newer = "the file's format version, 2, is newer than this plugin's, 1; nothing was imported";
    const calls = fakeServer(base, [camera('c1')], { 'cameras/import': { status: 400, body: { error: newer } } });
    await shown();
    choose(new File([JSON.stringify({ ...FILE, formatVersion: 2 })], 'cameras.json'));
    expect((await screen.findByRole('alert')).textContent).toBe(newer);
    choose(new File(['not json'], 'cameras.json'));
    await waitFor(() => { expect(screen.getByRole('alert').textContent).toBe('The file is not JSON; it is not a cameras file'); });
    choose(new File(['x'.repeat(1024 * 1024 + 1)], 'cameras.json'));
    await waitFor(() => { expect(screen.getByRole('alert').textContent).toBe('The file is larger than 1 MiB; it is not a cameras file'); });
    expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1);
    expect(screen.queryByRole('list', { name: 'Imported cameras' })).toBeNull();
  });

  it('criterion 33: a camera with Platform missing cannot start; its form takes the selected Simulation track by Use selection, saved with Save', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const missing = camera('c1', { platform: null, platformName: 'Owl 3', platformPosition: null, state: 'platformMissing' });
    const calls = fakeServer(base, [missing]);
    const { ctx, map } = await shown();
    const row = screen.getByRole('listitem', { name: 'Owl 3' });
    expect(row.textContent).toContain('Platform missing');
    const start = within(row).getByRole<HTMLButtonElement>('button', { name: 'Start' });
    expect(start.disabled).toBe(true);
    expect(start.title).toBe(PLATFORM_MISSING_HINT);
    const form = await openForm('Owl 3');
    const field = within(form).getByRole<HTMLInputElement>('textbox', { name: 'Platform' });
    expect(field.placeholder).toBe('Missing: was Owl 3');
    const use = within(form).getByRole<HTMLButtonElement>('button', { name: 'Use selection as the platform' });
    expect(use.disabled).toBe(true);
    ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)] });
    ctx.setServerObjects([symbol(NEW_TRACK, SIM_LAYER, 'Owl 4')]);
    act(() => { map.selection.set([NEW_TRACK]); });
    await waitFor(() => { expect(use.disabled).toBe(false); });
    fireEvent.click(use);
    expect(field.value).toBe('Owl 4');
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1); });
    expect(calls.find((c) => c.method === 'POST')).toMatchObject({ path: 'cameras/c1', body: { platform: NEW_TRACK } });
  });

  it("criterion 33: a refused platform shows the server's message at the Platform field", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const missing = camera('c1', { platform: null, platformName: 'Owl 3', platformPosition: null, state: 'platformMissing' });
    fakeServer(base, [missing, camera('c2')], { 'cameras/c1': { status: 409, body: { error: 'the track already has a camera', field: 'platform' } } });
    const { ctx, map } = await shown();
    const form = await openForm('Owl 3');
    ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)] });
    ctx.setServerObjects([symbol(PLATFORM, SIM_LAYER, 'Hawk 1')]);
    act(() => { map.selection.set([PLATFORM]); });
    const use = within(form).getByRole<HTMLButtonElement>('button', { name: 'Use selection as the platform' });
    await waitFor(() => { expect(use.disabled).toBe(false); });
    fireEvent.click(use);
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    expect(await within(form).findByText('the track already has a camera')).toBeTruthy();
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('criterion 54 (M11 V3, function 34): every camera has the Platform field with Use selection; another track is saved as its platform', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1', { settings: { ...SETTINGS, azimuth: 15 } })]);
    const { ctx, map } = await shown();
    const form = await openForm('Hawk 1');
    const field = within(form).getByRole<HTMLInputElement>('textbox', { name: 'Platform' });
    expect(field.value).toBe('Hawk 1');
    const use = within(form).getByRole<HTMLButtonElement>('button', { name: 'Use selection as the platform' });
    expect(use.disabled).toBe(true);
    ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)] });
    ctx.setServerObjects([symbol(PLATFORM, SIM_LAYER, 'Hawk 1'), symbol(NEW_TRACK, SIM_LAYER, 'Eagle 2')]);
    act(() => { map.selection.set([PLATFORM]); });
    await waitFor(() => { expect(use.title).toBe('The selected track is the platform already'); });
    expect(use.disabled).toBe(true);
    act(() => { map.selection.set([NEW_TRACK]); });
    await waitFor(() => { expect(use.disabled).toBe(false); });
    fireEvent.click(use);
    expect(field.value).toBe('Eagle 2');
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1); });
    expect(calls.find((c) => c.method === 'POST')).toMatchObject({ path: 'cameras/c1', body: { platform: NEW_TRACK, azimuth: 15 } });
  });

  it('function 34: a platform chosen by mistake is taken back by selecting the platform again', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [camera('c1')]);
    const { ctx, map } = await shown();
    const form = await openForm('Hawk 1');
    const field = within(form).getByRole<HTMLInputElement>('textbox', { name: 'Platform' });
    const use = within(form).getByRole<HTMLButtonElement>('button', { name: 'Use selection as the platform' });
    ctx.live.snapshot({ layers: [layer(SIM_LAYER, SIMULATION)] });
    ctx.setServerObjects([symbol(PLATFORM, SIM_LAYER, 'Hawk 1'), symbol(NEW_TRACK, SIM_LAYER, 'Eagle 2')]);
    act(() => { map.selection.set([NEW_TRACK]); });
    await waitFor(() => { expect(use.disabled).toBe(false); });
    fireEvent.click(use);
    expect(field.value).toBe('Eagle 2');
    act(() => { map.selection.set([PLATFORM]); });
    await waitFor(() => { expect(use.title).toBe('Keep the camera on its platform'); });
    expect(use.disabled).toBe(false);
    fireEvent.click(use);
    expect(field.value).toBe('Hawk 1');
    expect(use.disabled).toBe(true);
    fireEvent.click(within(form).getByRole('button', { name: 'Save' }));
    await waitFor(() => { expect(calls.filter((c) => c.method === 'POST')).toHaveLength(1); });
    expect(calls.find((c) => c.method === 'POST')?.body).not.toHaveProperty('platform');
  });

  it('function 34: a camera whose platform is gone points to Use selection, not to a new camera', async () => {
    fakeServer(createFakeContext({ pluginId: manifest.id }).serverBase, [camera('c1', { state: 'platformGone', platformPosition: null })]);
    await shown();
    const start = within(screen.getByRole('listitem', { name: 'Hawk 1' })).getByRole<HTMLButtonElement>('button', { name: 'Start' });
    expect(start.disabled).toBe(true);
    expect(start.title).toContain('Use selection');
    const form = await openForm('Hawk 1');
    expect(within(form).getByRole('button', { name: 'Use selection as the platform' })).toBeDefined();
  });
});

describe('the scenario service uav-simulation.scenario (M11 V2, criterion 52)', () => {
  const PART = { kind: 'uav-simulation.cameras', formatVersion: 1, pluginVersion: '0.1.0', exported: '2026-12-07T10:00:00Z', cameras: [] };

  it('is listed in provides and provided, also to a user without view', async () => {
    expect(manifest.provides).toEqual(['uav-simulation.scenario']);
    const { ctx } = await activated([]);
    expect(ctx.addedPanels).toHaveLength(0);
    await expect(ctx.services.get(SCENARIO)).resolves.toBeDefined();
  });

  it('exportCameras gives the cameras file from GET /cameras/export', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const calls = fakeServer(base, [], { 'GET cameras/export': { status: 200, body: PART } });
    const { ctx } = await activated();
    await expect((await ctx.services.get(SCENARIO)).exportCameras()).resolves.toEqual(PART);
    expect(calls.some((c) => c.method === 'GET' && c.path === 'cameras/export')).toBe(true);
  });

  it('importCameras posts {part, remap, mode} to POST /cameras/scenario and gives its lines', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    const lines = [
      { camera: PLATFORM, name: 'Hawk 1', outcome: 'added' },
      { camera: '#2', name: 'Owl 3', outcome: 'dropped', missing: ['platform'] },
    ];
    const calls = fakeServer(base, [], { 'cameras/scenario': { status: 200, body: { lines } } });
    const { ctx } = await activated();
    const report = await (await ctx.services.get(SCENARIO)).importCameras(PART, { [OTHER]: PLATFORM }, 'as-new');
    expect(report.lines).toEqual(lines);
    expect(calls.find((c) => c.path === 'cameras/scenario')?.body).toEqual({ part: PART, remap: { [OTHER]: PLATFORM }, mode: 'as-new' });
  });

  it('without edit both reject with an Error that says why', async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [], { 'GET cameras/export': { status: 403, body: { error: 'forbidden' } }, 'cameras/scenario': { status: 403, body: { error: 'forbidden' } } });
    const { ctx } = await activated([VIEW, RUN]);
    const scenario = await ctx.services.get(SCENARIO);
    await expect(scenario.exportCameras()).rejects.toThrow(/not exported.*plugin\.uav-simulation\.edit/);
    await expect(scenario.importCameras(PART, {}, 'merge')).rejects.toThrow(/not imported.*plugin\.uav-simulation\.edit/);
  });

  it("a part refused whole rejects with the server's reason", async () => {
    const base = createFakeContext({ pluginId: manifest.id }).serverBase;
    fakeServer(base, [], { 'cameras/scenario': { status: 400, body: { error: "the file's format version, 2, is newer than this plugin's, 1; nothing was imported" } } });
    const { ctx } = await activated();
    await expect((await ctx.services.get(SCENARIO)).importCameras(PART, {}, 'merge')).rejects.toThrow(/newer than this plugin's/);
  });
});
