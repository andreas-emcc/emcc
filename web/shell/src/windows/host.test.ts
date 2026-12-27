import { describe, expect, it, vi } from 'vitest';
import type { JsonValue, Unsubscribe, WindowView } from '@emc2/plugin-sdk';
import { placeOf, windowAddress } from './address.ts';
import { placeKey, WindowHost, type ChannelLike } from './host.ts';

/** Channels of one browser: a message reaches the other channels of its name, never its sender, a moment later. */
function browser() {
  const open = new Set<{ name: string; listeners: Set<(e: { data: unknown }) => void> }>();
  const make = (name: string): ChannelLike => {
    const me = { name, listeners: new Set<(e: { data: unknown }) => void>() };
    open.add(me);
    return {
      postMessage: (data) => {
        const copy: unknown = structuredClone(data);
        queueMicrotask(() => { open.forEach((c) => { if (c !== me && c.name === name) c.listeners.forEach((l) => { l({ data: copy }); }); }); });
      },
      addEventListener: (_type, l) => { me.listeners.add(l); },
      removeEventListener: (_type, l) => { me.listeners.delete(l); },
      close: () => { open.delete(me); },
    };
  };
  return { make };
}

function memoryStorage() {
  const items = new Map<string, string>();
  return { getItem: (k: string) => items.get(k) ?? null, setItem: (k: string, v: string) => { items.set(k, v); }, items };
}

const hooks = { track: (u: Unsubscribe) => u, ignored: () => false, run: (_what: string, code: () => void) => { code(); } };
const VIEW: WindowView = { id: 'wall', title: 'FMV wall', component: () => null };
const tick = () => new Promise((r) => setTimeout(r, 0));

describe('a window page\'s address', () => {
  it('names the plugin, the view, the key and the parameters in its hash, and a bad one names none', () => {
    const address = windowAddress({ plugin: 'fmv', viewId: 'video', key: 'video-l1', params: { link: 'l1', n: 2 } });
    expect(address.startsWith('/window.html#')).toBe(true);
    expect(placeOf(address.slice(address.indexOf('#')))).toEqual({ plugin: 'fmv', viewId: 'video', key: 'video-l1', params: { link: 'l1', n: 2 } });
    expect(placeOf('#view=video&key=k')).toEqual({ problem: 'it names no plugin' });
    expect(placeOf('#plugin=fmv&view=Video&key=k')).toEqual({ problem: 'it names no window view' });
    expect(placeOf('#plugin=fmv&view=video&key=a b')).toMatchObject({ problem: expect.stringContaining('window key') as unknown });
    expect(placeOf('#plugin=fmv&view=video&key=k&params=%5B1%5D')).toEqual({ problem: 'window parameters are a JSON object' });
    expect(placeOf('#plugin=fmv&view=video&key=k&params=%7B')).toEqual({ problem: 'its parameters are not JSON' });
    expect(placeOf(`#plugin=fmv&view=video&key=k&params=${encodeURIComponent(JSON.stringify({ x: 'y'.repeat(5000) }))}`))
      .toMatchObject({ problem: expect.stringContaining('more than 4096') as unknown });
  });
});

describe('the shell\'s windows', () => {
  it('opens a window of the plugin\'s own view, under a name per key, at the given size the first time', async () => {
    const openWindow = vi.fn(() => ({}));
    const host = new WindowHost({ current: null, openWindow, channel: browser().make, storage: memoryStorage(), askMs: 5 });
    const windows = host.forPlugin('fmv', hooks);
    windows.addView(VIEW);
    expect(windows.current).toBeNull();
    await expect(windows.open('wall', { key: 'wall', params: { mode: 'grid' }, width: 1280, height: 720 })).resolves.toBe('opened');
    const [url, name, features] = openWindow.mock.calls[0] as unknown as [string, string, string];
    expect(placeOf(url.slice(url.indexOf('#')))).toEqual({ plugin: 'fmv', viewId: 'wall', key: 'wall', params: { mode: 'grid' } });
    expect(name).toBe('emc2-window:fmv:wall');
    expect(features).toBe('popup,width=1280,height=720');
  });

  it('answers blocked when the browser blocks the pop-up, and throws for an unknown view, a bad key or big parameters', async () => {
    const host = new WindowHost({ current: null, openWindow: () => null, channel: browser().make, storage: null, askMs: 5 });
    const windows = host.forPlugin('fmv', hooks);
    windows.addView(VIEW);
    await expect(windows.open('wall', { key: 'wall' })).resolves.toBe('blocked');
    expect(() => windows.open('video', { key: 'v' })).toThrow('fmv has no window view video');
    expect(() => windows.open('wall', { key: 'no spaces' })).toThrow('window key');
    expect(() => windows.open('wall', { key: 'k', params: { x: 'y'.repeat(5000) } })).toThrow('more than 4096');
    expect(() => windows.addView(VIEW)).toThrow('registered already');
    expect(() => windows.addView({ ...VIEW, id: 'Bad' })).toThrow('lowercase words');
  });

  it('brings an open window of the key to the front, from any page, instead of opening another', async () => {
    const b = browser();
    const focus = vi.fn();
    new WindowHost({ current: { plugin: 'fmv', viewId: 'wall', key: 'wall', params: {} }, channel: b.make, focus, storage: null });
    const openWindow = vi.fn(() => ({}));
    const main = new WindowHost({ current: null, openWindow, channel: b.make, storage: null, askMs: 50 });
    const windows = main.forPlugin('fmv', hooks);
    windows.addView(VIEW);
    await expect(windows.open('wall', { key: 'wall', params: { other: true } })).resolves.toBe('focused');
    await tick();
    expect(focus).toHaveBeenCalledOnce();
    expect(openWindow).not.toHaveBeenCalled();
    await expect(windows.open('wall', { key: 'wall-2' })).resolves.toBe('opened'); // another key: no answer
  });

  it('keeps a window\'s size and position per plugin and key, and the next open uses them', async () => {
    const storage = memoryStorage();
    const page = new WindowHost({ current: { plugin: 'fmv', viewId: 'wall', key: 'wall', params: {} }, channel: browser().make, storage });
    page.keepPlace({ width: 1000, height: 700, left: 1920, top: 40 });
    expect(JSON.parse(storage.items.get(placeKey('fmv', 'wall')) ?? 'null')).toEqual({ width: 1000, height: 700, left: 1920, top: 40 });

    const openWindow = vi.fn<(url: string, name: string, features: string) => unknown>(() => ({}));
    const main = new WindowHost({ current: null, openWindow, channel: browser().make, storage, askMs: 5 });
    const windows = main.forPlugin('fmv', hooks);
    windows.addView(VIEW);
    await windows.open('wall', { key: 'wall', width: 640, height: 480 });
    expect(openWindow.mock.calls[0]?.[2]).toBe('popup,width=1000,height=700,left=1920,top=40');
    storage.setItem(placeKey('fmv', 'bad'), '{"width":"x"}');
    expect(main.keptPlace('fmv', 'bad')).toBeNull();
  });

  it('sends messages to the plugin\'s other pages with the sender\'s key, never to the sender or another plugin', async () => {
    const b = browser();
    const main = new WindowHost({ current: null, channel: b.make, storage: null }).forPlugin('fmv', hooks);
    const wall = new WindowHost({ current: { plugin: 'fmv', viewId: 'wall', key: 'wall', params: {} }, channel: b.make, storage: null }).forPlugin('fmv', hooks);
    const other = new WindowHost({ current: null, channel: b.make, storage: null }).forPlugin('cot', hooks);
    const got: [string, JsonValue, string | null][] = [];
    main.onMessage((m, from) => { got.push(['main', m, from.key]); });
    wall.onMessage((m, from) => { got.push(['wall', m, from.key]); });
    other.onMessage((m, from) => { got.push(['cot', m, from.key]); });
    main.post({ focus: 'l2' });
    wall.post('ready');
    await tick();
    expect(got).toEqual([['wall', { focus: 'l2' }, null], ['main', 'ready', 'wall']]);
    expect(wall.current).toEqual({ viewId: 'wall', key: 'wall', params: {} });
    expect(() => { main.post({ big: 'x'.repeat(70_000) }); }).toThrow('more than 65536');
  });

  it('carries the title, clamps the plugin\'s size, and names windows so no two plugins\' keys meet (the review of C3)', async () => {
    const openWindow = vi.fn<(url: string, name: string, features: string) => unknown>(() => ({ closed: false }));
    const host = new WindowHost({ current: null, openWindow, channel: browser().make, storage: null, askMs: 5 });
    const ab = host.forPlugin('a-b', hooks);
    ab.addView(VIEW);
    const a = host.forPlugin('a', hooks);
    a.addView(VIEW);
    await ab.open('wall', { key: 'c', title: 'Hawk 1', width: 50, height: Number.NaN });
    await a.open('wall', { key: 'b-c', width: 99_999, height: '100,noopener' as unknown as number });
    const [url1, name1, features1] = openWindow.mock.calls[0] ?? [];
    const [, name2, features2] = openWindow.mock.calls[1] ?? [];
    expect(placeOf((url1 ?? '').slice((url1 ?? '').indexOf('#')))).toMatchObject({ title: 'Hawk 1' });
    expect(features1).toBe('popup,width=200,height=600');
    expect(features2).toBe('popup,width=10000,height=600');
    expect(name1).toBe('emc2-window:a-b:c');
    expect(name2).toBe('emc2-window:a:b-c');
  });

  it('counts a window it opened that is not closed, and its own key, as open: focused, no second window', async () => {
    const opened = { closed: false, focus: vi.fn() };
    const openWindow = vi.fn(() => opened);
    const host = new WindowHost({ current: null, openWindow, channel: browser().make, storage: null, askMs: 5 });
    const windows = host.forPlugin('fmv', hooks);
    windows.addView(VIEW);
    await expect(windows.open('wall', { key: 'wall' })).resolves.toBe('opened');
    await expect(windows.open('wall', { key: 'wall' })).resolves.toBe('focused'); // still loading: it cannot answer yet
    expect(opened.focus).toHaveBeenCalledOnce();
    opened.closed = true;
    await expect(windows.open('wall', { key: 'wall' })).resolves.toBe('opened');
    expect(openWindow).toHaveBeenCalledTimes(2);

    const page = new WindowHost({ current: { plugin: 'fmv', viewId: 'wall', key: 'wall', params: {} }, openWindow, channel: browser().make, storage: null, askMs: 5 })
      .forPlugin('fmv', hooks);
    page.addView(VIEW);
    await expect(page.open('wall', { key: 'wall' })).resolves.toBe('focused');
    expect(openWindow).toHaveBeenCalledTimes(2);
  });

  it('keeps no position that is off the screen, as a minimised window reports', () => {
    const storage = memoryStorage();
    const page = new WindowHost({ current: { plugin: 'fmv', viewId: 'wall', key: 'wall', params: {} }, channel: browser().make, storage });
    page.keepPlace({ width: 800, height: 500, left: -32_000, top: -32_000 });
    expect(JSON.parse(storage.items.get(placeKey('fmv', 'wall')) ?? 'null')).toEqual({ width: 800, height: 500 });
    storage.setItem(placeKey('fmv', 'wall'), JSON.stringify({ width: 800, height: 500, left: -32_000, top: 10 }));
    expect(page.keptPlace('fmv', 'wall')).toEqual({ width: 800, height: 500, top: 10 });
  });

  it('gives the main page no current window, and a fenced plugin no messages either way', async () => {
    const b = browser();
    const main = new WindowHost({ current: null, channel: b.make, storage: null });
    expect(main.forPlugin('fmv', hooks).current).toBeNull();
    const fenced = main.forPlugin('fmv', { ...hooks, ignored: () => true });
    const listener = vi.fn();
    fenced.onMessage(listener);
    new WindowHost({ current: null, channel: b.make, storage: null }).forPlugin('fmv', hooks).post('hello');
    const sent = vi.fn();
    const watcher = new WindowHost({ current: null, channel: b.make, storage: null }).forPlugin('fmv', hooks);
    watcher.onMessage(sent);
    fenced.post('from the fenced');
    await tick();
    expect(listener).not.toHaveBeenCalled();
    expect(sent).toHaveBeenCalledTimes(1); // the first page's "hello", not the fenced one's
  });

  it('removes a view with its Unsubscribe, and does nothing for a fenced plugin', () => {
    const host = new WindowHost({ current: null, channel: browser().make, storage: null });
    const remove = host.forPlugin('fmv', hooks).addView(VIEW);
    expect(host.view('fmv', 'wall')).toBe(VIEW);
    remove();
    expect(host.view('fmv', 'wall')).toBeNull();
    const fenced = host.forPlugin('fmv', { ...hooks, ignored: () => true });
    fenced.addView(VIEW);
    expect(host.view('fmv', 'wall')).toBeNull();
  });
});
