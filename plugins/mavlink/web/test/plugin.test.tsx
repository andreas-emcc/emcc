import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { MAP_VIEW } from '@emc2/plugin-sdk';
import { createFakeContext, createFakeMapView, createFakeUser } from '@emc2/plugin-sdk/testing';
import manifest from '../../plugin.json' with { type: 'json' };
import pkg from '../package.json' with { type: 'json' };
import plugin from '../src/index.tsx';

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

const OBJECT = '0193a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5c';

/** A GET vehicles answer: one link with one vehicle, handed over or not. */
function answer(handedOver: boolean, mission: unknown = { count: 0, current: null, version: 0 }): unknown {
  return {
    links: [
      {
        id: 'l-1',
        name: 'qgc-1',
        state: 'Controller heard',
        degraded: false,
        heard: true,
        signed: true,
        vehicles: [
          {
            id: 'v-1',
            object: OBJECT,
            name: 'Hawk 1',
            systemId: 1,
            kind: 'multirotor',
            handedOver,
            armed: true,
            mode: 'Hold',
            onGround: false,
            altitude: 42.4,
            speed: 3.25,
            mission,
          },
        ],
      },
    ],
  };
}

/** Criterion 30's mission as GET vehicles/v-1/mission gives it: take-off, three waypoints (latitude ≠ longitude), a point to look at, return. */
const MISSION = {
  vehicle: 'v-1',
  version: 1,
  current: 2,
  items: [
    { seq: 0, command: 22, position: null, height: 40 },
    { seq: 1, command: 16, position: [17.3, 62.402], height: 40 },
    { seq: 2, command: 16, position: [17.304, 62.402], height: 50 },
    { seq: 3, command: 195, position: [17.31, 62.41], height: 10 },
    { seq: 4, command: 16, position: [17.304, 62.4], height: 50 },
    { seq: 5, command: 20, position: null, height: null },
  ],
};

/** Stubs fetch: GET vehicles answers `state()`, GET vehicles/v-1/mission `mission()`, a POST answers 200 and is recorded. */
function server(state: () => unknown, mission: () => unknown = () => MISSION) {
  const posts: string[] = [];
  const fetch = vi.fn((url: string, init?: RequestInit) => {
    if (url.endsWith('/mission')) return Promise.resolve(new Response(JSON.stringify(mission()), { status: 200 }));
    if (init?.method === 'POST') {
      posts.push(url);
      return Promise.resolve(new Response(JSON.stringify({ vehicle: 'v-1', handedOver: url.endsWith('hand-over') }), { status: 200 }));
    }
    return Promise.resolve(new Response(JSON.stringify(state()), { status: 200 }));
  });
  vi.stubGlobal('fetch', fetch);
  return { fetch, posts };
}

const SIMULATION = { id: 'simulator.simulation', name: 'Simulation', viewPermission: 'plugin.simulator.view', order: 100 };

async function activated(permissions: readonly string[], workspace = 'core.view') {
  const ctx = createFakeContext({ pluginId: manifest.id, user: createFakeUser({ permissions }), uses: [], workspaces: [SIMULATION], workspace });
  const map = createFakeMapView();
  ctx.provideAs(MAP_VIEW, map);
  await plugin.activate(ctx);
  await act(async () => {
    await Promise.resolve();
  });
  return { ctx, map };
}

describe('the mavlink web part', () => {
  it('is named after the plugin id and lists its CSS', () => {
    expect(pkg.name).toBe(`@emc2/plugin-${manifest.id}`);
    expect(manifest.web.css).toEqual([`${manifest.id}.css`]);
  });

  it('adds nothing without plugin.mavlink.view', async () => {
    const { ctx } = await activated([]);
    expect(ctx.addedPanels).toEqual([]);
  });

  it('adds the Vehicles panel in Simulation only, with an icon and no repeated title', async () => {
    const { ctx } = await activated(['plugin.mavlink.view']);
    const panel = ctx.addedPanels[0]?.panel;
    if (!panel) throw new Error('no panel');
    expect(panel.id).toBe('vehicles');
    expect(panel.workspaces).toEqual(['simulator.simulation']);
    expect(panel.icon).toBeDefined();
  });

  it('shows each link and vehicle, and hands over and takes back with control', async () => {
    let handedOver = false;
    const { posts } = server(() => answer(handedOver));
    const { ctx } = await activated(['plugin.mavlink.view', 'plugin.mavlink.control']);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    expect(await screen.findByText('Hawk 1')).toBeDefined();
    expect(screen.getByText('Controller heard')).toBeDefined(); // the state says it, once (the UDA's K4 finding)
    expect(screen.getByText('Signed')).toBeDefined();
    expect(screen.queryByText('Controller heard · Signed', { exact: false })).toBeNull();
    const line = screen.getByText('42 m above home').parentElement;
    expect(line?.textContent).toBe('42 m above home·3.3 m/s·Mission –'); // parted by " · " (the UXA's U1), the gaps are the flex gap
    expect(screen.getByText('42 m above home')).toBeDefined();
    expect(screen.getByText('3.3 m/s')).toBeDefined();
    expect(screen.getByText('Hold')).toBeDefined();
    expect(screen.getByText('Mission –')).toBeDefined();
    fireEvent.click(screen.getByRole('button', { name: 'Hand over Hawk 1' }));
    expect(await screen.findByRole('button', { name: 'Take back Hawk 1' })).toBeDefined();
    expect(posts).toEqual([`${ctx.serverBase}vehicles/v-1/hand-over`]);
    handedOver = true;
    fireEvent.click(screen.getByRole('button', { name: 'Take back Hawk 1' }));
    expect(await screen.findByRole('button', { name: 'Hand over Hawk 1' })).toBeDefined();
    expect(posts.at(-1)).toBe(`${ctx.serverBase}vehicles/v-1/take-back`);
  });

  it('is read only without control, with a hint', async () => {
    server(() => answer(false));
    const { ctx } = await activated(['plugin.mavlink.view']);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    const button = await screen.findByRole('button', { name: 'Hand over Hawk 1' });
    expect((button as HTMLButtonElement).disabled).toBe(true);
    expect(screen.getByText('needs the MAVLink control permission', { exact: false })).toBeDefined();
  });

  it('selects the vehicle on the map when its row is clicked', async () => {
    server(() => answer(false));
    const { ctx, map } = await activated(['plugin.mavlink.view']);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    fireEvent.click(await screen.findByText('Hawk 1'));
    expect(map.selection.value).toEqual([OBJECT]);
    expect(screen.getByRole('option', { selected: true })).toBeDefined();
  });

  it('reads GET vehicles once a second while shown, and stops when closed', async () => {
    vi.useFakeTimers();
    const { fetch } = server(() => answer(false));
    const { ctx } = await activated(['plugin.mavlink.view']);
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    const view = render(<Panel />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(3_000);
    });
    const reads = fetch.mock.calls.length;
    expect(reads).toBeGreaterThanOrEqual(3);
    expect(reads).toBeLessThanOrEqual(4);
    view.unmount();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(3_000);
    });
    expect(fetch.mock.calls.length).toBe(reads);
  });

  it("shows the mission's place and draws each mission in Simulation, numbered, the current item marked", async () => {
    const { fetch } = server(() => answer(true, { count: 6, current: 2, version: 1 }));
    const { ctx, map } = await activated(['plugin.mavlink.view'], 'simulator.simulation');
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    expect(await screen.findByText('Mission 3 / 6')).toBeDefined();
    await act(async () => {
      await Promise.resolve();
    });
    const drawn = map.overlayItems.at(-1) ?? [];
    expect(map.overlayProblems.at(-1)).toBeNull();
    const lines = drawn.filter((i) => i.kind === 'line');
    expect(lines).toHaveLength(2); // the halo and the line
    // Through the waypoints in longitude, latitude order; the point to look at is not on the way.
    expect(lines[1]?.kind === 'line' ? lines[1].positions : []).toEqual([
      [17.3, 62.402],
      [17.304, 62.402],
      [17.304, 62.4],
    ]);
    const labels = drawn.flatMap((i) => (i.kind === 'label' ? [i.text] : []));
    expect(labels).toEqual(['2', '▶ 3', '5']);
    expect(fetch.mock.calls.filter(([url]) => url.endsWith('vehicles/v-1/mission'))).toHaveLength(1);
  });

  it('reads a mission again only when its version changes, and clears it when it is gone', async () => {
    vi.useFakeTimers();
    let mission: unknown = { count: 6, current: 2, version: 1 };
    const { fetch } = server(() => answer(true, mission));
    const { ctx, map } = await activated(['plugin.mavlink.view'], 'simulator.simulation');
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(3_000);
    });
    const reads = () => fetch.mock.calls.filter(([url]) => url.endsWith('/mission')).length;
    expect(reads()).toBe(1);
    mission = { count: 6, current: 3, version: 2 };
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_000);
    });
    expect(reads()).toBe(2);
    mission = { count: 0, current: null, version: 3 };
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_000);
    });
    expect(map.overlayItems.at(-1)).toEqual([]);
  });

  it('hides the missions with its switch, kept in the setup share, and outside Simulation', async () => {
    server(() => answer(true, { count: 6, current: 2, version: 1 }));
    const { ctx, map } = await activated(['plugin.mavlink.view'], 'simulator.simulation');
    const Panel = ctx.addedPanels[0]?.panel.component;
    if (!Panel) throw new Error('no panel');
    render(<Panel />);
    await screen.findByText('Mission 3 / 6');
    await act(async () => {
      await Promise.resolve();
    });
    expect((map.overlayItems.at(-1) ?? []).length).toBeGreaterThan(0);
    fireEvent.click(screen.getByLabelText('Show missions on the map'));
    expect(map.overlayItems.at(-1)).toEqual([]);
    expect(ctx.saveSetup()).toEqual({ showMissions: false });
    ctx.restoreSetup({ showMissions: true });
    expect((map.overlayItems.at(-1) ?? []).length).toBeGreaterThan(0);
    map.switchWorkspace();
    ctx.switchWorkspace('core.view');
    expect(map.overlayItems.at(-1)).toEqual([]);
  });
});
