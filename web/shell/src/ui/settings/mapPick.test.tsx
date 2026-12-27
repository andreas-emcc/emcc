import type { Position } from '@emc2/plugin-sdk';
import { createFakeMapView } from '@emc2/plugin-sdk/testing';
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { App } from '../../App.tsx';
import { settingsServices } from '../../testing/fakes.ts';
import { ShellStore } from '../store.ts';
import { MapPick } from './mapPick.ts';

const HERE: Position = [14.636812, 63.179202];

afterEach(() => {
  cleanup();
  window.location.hash = '';
});

describe('"Pick on map" (ADR-0075 point 3, owner ASR A; M12 C5)', () => {
  it('runs the map\'s pickPoint for the field, and gives its point', async () => {
    const store = new ShellStore();
    const map = createFakeMapView();
    const picking = new MapPick(store, () => Promise.resolve(map)).pick('Home');
    await act(async () => { await Promise.resolve(); });
    expect(store.getView().picking).toBe('Home');
    expect(map.runningInteraction).toBe('pickPoint');

    act(() => { map.completeInteraction(HERE); });
    expect(await picking).toEqual(HERE);
    expect(store.getView().picking).toBeNull();
  });

  it('ends with nothing on the bar\'s cancel (the store\'s), on the map\'s own Escape, and on a click on a view tab (A3)', async () => {
    const store = new ShellStore();
    const map = createFakeMapView();
    const pick = new MapPick(store, () => Promise.resolve(map));

    let picking = pick.pick('Home');
    await act(async () => { await Promise.resolve(); });
    act(() => { store.setPicking(null); });
    expect(await picking).toBeNull();
    expect(map.runningInteraction, 'the map\'s interaction ended too').toBeNull();

    picking = pick.pick('Home');
    await act(async () => { await Promise.resolve(); });
    act(() => { map.completeInteraction(null); }); // the map view's Escape or right click
    expect(await picking).toBeNull();
    expect(store.getView().picking).toBeNull();

    picking = pick.pick('Home');
    await act(async () => { await Promise.resolve(); });
    act(() => { store.setTab('monitor'); });
    expect(await picking).toBeNull();
    expect(store.getView().picking).toBeNull();
  });

  it('gives nothing without a map, and starts nothing', async () => {
    const store = new ShellStore();
    expect(await new MapPick(store, () => Promise.resolve(null)).pick('Home')).toBeNull();
    expect(store.getView().picking).toBeNull();
  });

  it('shows the map with the bar while Settings stays mounted, hidden, and comes back to it as it was', () => {
    window.location.hash = '#settings';
    const store = new ShellStore();
    render(<App store={store} services={settingsServices()} />);
    act(() => { store.setLogin({ mode: 'none', user: { id: 'local', name: 'Local user' } }); });
    const settings = screen.getByRole('tabpanel', { name: 'Settings' });
    const map = () => screen.getByRole('main', { name: 'Map Pane', hidden: true }).closest<HTMLElement>('.view-map');
    expect(map()?.getAttribute('aria-hidden')).toBe('true');
    expect(store.getView().mapSeen, 'the map was never shown').toBe(false);

    act(() => { store.setPicking('Home'); });
    // one live region, the SDK's Notice (CR-0068 part 6), not two nested ones (the ITA's finding)
    expect(screen.getAllByRole('status').filter((s) => s.textContent.includes('Click the position for Home. Esc cancels.')), 'said once by a screen reader').toHaveLength(1);
    expect(map()?.getAttribute('aria-hidden'), 'the map shows').toBe('false');
    expect(settings.isConnected, 'Settings is still mounted').toBe(true);
    expect(settings.closest<HTMLElement>('.other-view-holder')?.hidden).toBe(true);
    expect(store.getView().tab, 'the view chosen stays Settings').toBe('settings');

    fireEvent.keyDown(window, { key: 'Escape' });
    expect(store.getView().picking).toBeNull();
    expect(screen.queryByText('Click the position for Home. Esc cancels.')).toBeNull();
    expect(screen.getByRole('tabpanel', { name: 'Settings' }), 'the same Settings, not a new one').toBe(settings);
    expect(settings.closest<HTMLElement>('.other-view-holder')?.hidden).toBe(false);

    act(() => { store.setPicking('Home'); });
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(store.getView().picking).toBeNull();
  });

  it('counts a workspace\'s map as seen once it has been shown', () => {
    const store = new ShellStore();
    render(<App store={store} services={settingsServices()} />);
    act(() => { store.setLogin({ mode: 'none', user: { id: 'local', name: 'Local user' } }); });
    expect(store.getView().mapSeen).toBe(true);
  });
});
