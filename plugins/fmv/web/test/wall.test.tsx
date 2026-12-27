// M12's F3: the wall and the video window (brief section 15, functions 55 to 61; criteria 89 to 98).
import { act, cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi, type MockInstance } from 'vitest';
import type { JsonValue, Settings } from '@emc2/plugin-sdk';
import { createFakeContext, createFakeUser, windowViewProps } from '@emc2/plugin-sdk/testing';
import manifest from '../../plugin.json' with { type: 'json' };
import plugin from '../src/index.tsx';
import { retryAfterSeconds, StreamLoader, type StreamLoaderError } from '../src/player.ts';
import { autoLayout, layoutLabel, layoutsFor, parseWallDocument, videoWindowKey, wallMax } from '../src/wall.ts';

interface FakePlayer {
  readonly source: { readonly url: string };
  readonly handlers: Map<string, (...args: unknown[]) => void>;
  destroyed: boolean;
}
const players: FakePlayer[] = [];

vi.mock('mpegts.js', () => ({
  default: {
    Events: { ERROR: 'error', LOADING_COMPLETE: 'loading_complete', MEDIA_INFO: 'media_info' },
    isSupported: () => true,
    createPlayer(source: FakePlayer['source']) {
      const p: FakePlayer = { source, handlers: new Map(), destroyed: false };
      players.push(p);
      return {
        on: (event: string, handler: (...args: unknown[]) => void) => {
          p.handlers.set(event, handler);
        },
        attachMediaElement: () => undefined,
        load: () => undefined,
        play: () => Promise.resolve(),
        destroy: () => {
          p.destroyed = true;
        },
      };
    },
  },
}));

/** A row of `GET /streams`; the stream's name differs from the link's id, as the server part may make it. */
const row = (i: number, over: Record<string, unknown> = {}) => ({
  link: `link-${i.toString()}`,
  name: `Link ${i.toString()}`,
  title: `Camera ${i.toString()}`,
  stream: `stream-${i.toString()}`,
  format: 'H.264',
  playable: true,
  h265: false,
  width: 1280,
  height: 720,
  bitRate: 4_000_000,
  state: 'live',
  label: 'UNCLASSIFIED',
  ...over,
});
const rows = (n: number) => Array.from({ length: n }, (_, i) => row(i + 1));

const list: { current: unknown } = { current: [] };
const fetchMock = vi.fn((url: string) => Promise.resolve(new Response(JSON.stringify(url.endsWith('/streams') ? list.current : []), { status: 200 })));
const streamReads = () => fetchMock.mock.calls.filter((c) => c[0].endsWith('/streams')).length;

const LINKS = { links: [{ id: 'link-1', name: 'Link 1', port: 14600 }] };
const settingsWith = (max?: number): Settings => (max === undefined ? LINKS : { ...LINKS, wallMaxVideos: max });

beforeEach(() => {
  vi.useFakeTimers();
  vi.stubGlobal('fetch', fetchMock);
  fetchMock.mockClear();
  list.current = [];
  players.length = 0;
  Object.defineProperty(window, 'innerWidth', { configurable: true, value: 1280 });
  Object.defineProperty(window, 'innerHeight', { configurable: true, value: 720 });
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

async function page(viewId: 'wall' | 'video', o: { params?: Record<string, JsonValue>; settings?: Settings; permissions?: readonly string[]; doc?: JsonValue; key?: string; before?: (ctx: ReturnType<typeof createFakeContext>) => void } = {}) {
  const ctx = createFakeContext({
    pluginId: manifest.id,
    settings: o.settings ?? settingsWith(),
    windowPage: { viewId, key: o.key ?? viewId, params: o.params ?? {} },
    ...(o.permissions === undefined ? {} : { user: createFakeUser({ permissions: o.permissions }) }),
  });
  if (o.doc !== undefined) await ctx.userDocuments.put('wall', o.doc);
  o.before?.(ctx);
  await plugin.activate(ctx);
  const view = ctx.windowViews.find((v) => v.id === viewId);
  if (view === undefined) throw new Error(`no view ${viewId}`);
  const titles: string[] = [];
  const View = view.component;
  const rendered = render(<View {...windowViewProps(ctx, titles)} />);
  await act(() => vi.advanceTimersByTimeAsync(0));
  return { ctx, titles, View, rendered };
}

const videosButton = () => screen.getByRole('button', { name: /^Videos \(/ });
function openVideos(): void {
  fireEvent.click(videosButton());
}
function check(title: string): void {
  fireEvent.click(screen.getByRole('checkbox', { name: title }));
}
const tiles = () => [...document.querySelectorAll<HTMLElement>('.fmv-wall-tile')];
const tileTitles = () => tiles().map((t) => t.getAttribute('aria-label'));
const tilesBox = () => document.querySelector<HTMLElement>('.fmv-wall-tiles');

describe('the views (criterion 89)', () => {
  it('registers video and wall with their titles in the main page, beside the panel', async () => {
    const ctx = createFakeContext({ pluginId: manifest.id, settings: LINKS });
    await plugin.activate(ctx);
    expect(ctx.windowViews.map((v) => [v.id, v.title])).toEqual([
      ['video', 'FMV video'],
      ['wall', 'FMV wall'],
    ]);
    expect(ctx.panels).toHaveLength(1);
  });

  it('in a window page adds no panel, no overlay and no settings field, starts no panel reading, and the wall renders', async () => {
    const { ctx } = await page('wall');
    expect(ctx.panels).toHaveLength(0);
    expect(ctx.overlays).toHaveLength(0);
    expect(ctx.settingsFields).toHaveLength(0);
    expect(fetchMock.mock.calls.some((c) => c[0].endsWith('/vehicle-links'))).toBe(false);
    expect(screen.getByText('No videos on the wall. Choose them under Videos.')).toBeDefined();
    expect(videosButton().textContent).toBe('Videos (0 of 4)');
  });
});

describe('the video window (function 56; criterion 91)', () => {
  it('plays the link the parameter names by the list\'s stream name, with the stream\'s title and classification', async () => {
    list.current = [row(1), row(2, { label: 'SECRET' })];
    const { ctx, titles } = await page('video', { params: { link: 'link-2' }, key: 'video-link-2' });
    expect(players.map((p) => p.source.url)).toEqual([`${ctx.serverBase}stream/stream-2`]);
    expect(titles).toEqual(['Camera 2']);
    expect(screen.getByText('SECRET')).toBeDefined();
    expect(screen.getByText('1280 × 720')).toBeDefined(); // the footer
  });

  it('ignores a stream, a URL or a host in the parameters', async () => {
    list.current = [row(1)];
    const { ctx } = await page('video', { params: { link: 'link-1', stream: 'other', url: 'http://elsewhere.test/x', host: 'elsewhere.test' } });
    expect(players.map((p) => p.source.url)).toEqual([`${ctx.serverBase}stream/stream-1`]);
  });

  it('says an unknown link is not in the list, keeps reading, and plays the link when it comes', async () => {
    list.current = [row(1)];
    await page('video', { params: { link: 'link-9' } });
    expect(screen.getByText('This stream is not in the FMV list.')).toBeDefined();
    expect(players).toHaveLength(0);
    list.current = [row(1), row(9)];
    await act(() => vi.advanceTimersByTimeAsync(2000));
    expect(players).toHaveLength(1);
  });

  it.each([[{}], [{ link: 42 }], [{ link: '' }]])('says the same for %j, with no request', async (params) => {
    list.current = [row(1)];
    await page('video', { params });
    expect(screen.getByText('This stream is not in the FMV list.')).toBeDefined();
    await act(() => vi.advanceTimersByTimeAsync(4000));
    expect(fetchMock).not.toHaveBeenCalled();
    expect(players).toHaveLength(0);
  });

  it('stops its player when it closes', async () => {
    list.current = [row(1)];
    const { rendered } = await page('video', { params: { link: 'link-1' } });
    rendered.unmount();
    expect(players[0]?.destroyed).toBe(true);
  });
});

describe('the video window\'s key (function 56; criterion 90)', () => {
  it('is video-<link id>, and for a long id at most 64 allowed characters, two ids two keys', () => {
    expect(videoWindowKey('01a2904b-ab5c-754b-8e1e-db63c63cd338')).toBe('video-01a2904b-ab5c-754b-8e1e-db63c63cd338');
    const a = 'a'.repeat(79) + 'b';
    const b = 'a'.repeat(79) + 'c';
    for (const id of [a, b, 'ö/ä €'.repeat(20)]) {
      const key = videoWindowKey(id);
      expect(key).toMatch(/^video-[A-Za-z0-9._-]*-[0-9a-f]{8}$/);
      expect(key.length).toBeLessThanOrEqual(64);
    }
    expect(videoWindowKey(a)).not.toBe(videoWindowKey(b));
    expect(videoWindowKey(a)).toHaveLength(63);
  });
});

describe('the Wall button (function 57; criterion 92)', () => {
  async function panel(permissions?: readonly string[]) {
    const ctx = createFakeContext({ pluginId: manifest.id, settings: LINKS, ...(permissions === undefined ? {} : { user: createFakeUser({ permissions }) }) });
    await plugin.activate(ctx);
    const Panel = ctx.panels[0]?.component;
    if (Panel === undefined) throw new Error('no panel');
    render(<Panel />);
    await act(() => vi.advanceTimersByTimeAsync(0));
    return ctx;
  }

  it('opens the wall with the key wall at 1280 × 720, and a second press focuses it', async () => {
    const ctx = await panel();
    fireEvent.click(screen.getByRole('button', { name: 'Wall' }));
    fireEvent.click(screen.getByRole('button', { name: 'Wall' }));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(ctx.windowOpens).toEqual([
      { viewId: 'wall', options: { key: 'wall', title: 'FMV wall', width: 1280, height: 720 }, result: 'opened' },
      { viewId: 'wall', options: { key: 'wall', title: 'FMV wall', width: 1280, height: 720 }, result: 'focused' },
    ]);
  });

  it('is hidden without plugin.fmv.view', async () => {
    await panel([]);
    expect(screen.queryByRole('button', { name: 'Wall' })).toBeNull();
  });

  it('says so in the panel when the browser blocks the window', async () => {
    const ctx = await panel();
    ctx.setWindowOpenResult('wall', 'blocked');
    fireEvent.click(screen.getByRole('button', { name: 'Wall' }));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(screen.getByText('The browser blocked the window; allow pop-ups for emcc.')).toBeDefined();
  });
});

describe('the popover and the limit (functions 57, 58 and 61; criterion 93)', () => {
  it('lets four of six be checked and disables the other two with their title', async () => {
    list.current = rows(6);
    await page('wall');
    openVideos();
    const popover = screen.getByRole('dialog', { name: 'Videos on the wall' });
    expect(within(popover).getAllByRole('checkbox')).toHaveLength(6);
    for (const i of [1, 2, 3, 4]) check(`Camera ${i.toString()}`);
    expect(videosButton().textContent).toBe('Videos (4 of 4)');
    for (const i of [5, 6]) {
      const box = screen.getByRole('checkbox', { name: `Camera ${i.toString()}` });
      expect(box.hasAttribute('disabled')).toBe(true);
      expect(box.closest('.fmv-wall-choice')?.getAttribute('title')).toBe('At most 4 videos on a wall (Settings › FMV)');
    }
    expect(within(popover).getAllByText('Live')).toHaveLength(6); // each row's state chip
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2', 'Camera 3', 'Camera 4']);
  });

  it('shows the first two when the limit drops to 2, and writes the document so', async () => {
    list.current = rows(6);
    const { ctx } = await page('wall');
    openVideos();
    for (const i of [1, 2, 3, 4]) check(`Camera ${i.toString()}`);
    await act(() => vi.advanceTimersByTimeAsync(1000));
    act(() => {
      ctx.changeSettings(settingsWith(2));
    });
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2']);
    expect(videosButton().textContent).toBe('Videos (2 of 2)');
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(ctx.storedUserDocuments['wall']).toMatchObject({ videos: [{ link: 'link-1', name: 'Link 1' }, { link: 'link-2', name: 'Link 2' }] });
  });

  it('reads wallMaxVideos from 1 to 4, and 4 for anything else (the owner\'s AWS B)', () => {
    expect([1, 2, 3, 4].map((n) => wallMax(settingsWith(n)))).toEqual([1, 2, 3, 4]);
    for (const v of [0, 5, 6, 2.5, '3', null]) expect(wallMax({ ...LINKS, wallMaxVideos: v })).toBe(4);
    expect(wallMax(LINKS)).toBe(4);
  });

  it('keeps the list\'s order on the wall, whatever the order checked', async () => {
    list.current = rows(4);
    await page('wall');
    openVideos();
    for (const i of [3, 1, 2]) check(`Camera ${i.toString()}`);
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2', 'Camera 3']);
  });
});

describe('the layouts (function 57; criterion 94)', () => {
  it('offers Auto and exactly the shapes with no column or row to spare, for 1 to 4', () => {
    const expected: Record<number, string[]> = {
      1: ['1 × 1'],
      2: ['2 × 1', '1 × 2'],
      3: ['3 × 1', '2 × 2', '1 × 3'],
      4: ['4 × 1', '2 × 2', '1 × 4'],
    };
    for (let n = 1; n <= 4; n++) expect(layoutsFor(n).map(layoutLabel)).toEqual(expected[n]);
    expect([1, 2, 3, 4].map((n) => layoutLabel(autoLayout(n)))).toEqual(['1 × 1', '2 × 1', '2 × 2', '2 × 2']);
  });

  it('lists them in the Layout select as the count changes, lays 4 and 3 as 2 × 2 on Auto, and falls back to Auto', async () => {
    list.current = rows(4);
    await page('wall');
    openVideos();
    const layout = () => screen.getByRole('combobox', { name: 'Layout' });
    const offered = () => [...layout().querySelectorAll('option')].map((o) => o.textContent);
    for (const i of [1, 2, 3, 4]) check(`Camera ${i.toString()}`);
    expect(offered()).toEqual(['Auto', '4 × 1', '2 × 2', '1 × 4']);
    expect(tilesBox()?.dataset['layout']).toBe('2x2');
    fireEvent.change(layout(), { target: { value: '4x1' } });
    expect(tilesBox()?.dataset['layout']).toBe('4x1');
    expect(tilesBox()?.className).toContain('fmv-wall-cols-4');
    check('Camera 4');
    expect(offered()).toEqual(['Auto', '3 × 1', '2 × 2', '1 × 3']); // 4 × 1 not for 3
    expect((layout() as HTMLSelectElement).value).toBe('auto');
    expect(tilesBox()?.dataset['layout']).toBe('2x2');
  });
});

describe('Teams (function 57; criterion 95)', () => {
  async function teams() {
    list.current = rows(3);
    const a = await page('wall');
    openVideos();
    for (const i of [1, 2, 3]) check(`Camera ${i.toString()}`);
    fireEvent.click(screen.getByRole('button', { name: 'Teams' }));
    return a;
  }
  const focusTitle = () => document.querySelector('.fmv-wall-focus')?.getAttribute('aria-label');

  it('makes the first checked video the focus, and a miniature the focus by its button', async () => {
    await teams();
    expect(screen.getByRole('button', { name: 'Teams' }).getAttribute('aria-pressed')).toBe('true');
    expect(focusTitle()).toBe('Camera 1');
    const pick = screen.getByRole('button', { name: 'Show Camera 3 large' });
    expect(pick.tagName).toBe('BUTTON'); // a native button: Enter and Space press it
    expect(pick.getAttribute('type')).toBe('button');
    fireEvent.click(pick);
    expect(focusTitle()).toBe('Camera 3');
    expect(screen.getByRole('button', { name: 'Show Camera 1 large' })).toBeDefined(); // the focus became a miniature
    expect(screen.queryByRole('button', { name: 'Show Camera 3 large' })).toBeNull();
  });

  it('keeps every player playing when the focus or the mode changes', async () => {
    await teams();
    fireEvent.click(screen.getByRole('button', { name: 'Show Camera 2 large' }));
    fireEvent.click(screen.getByRole('button', { name: 'Grid' }));
    expect(players).toHaveLength(3);
    expect(players.every((p) => !p.destroyed)).toBe(true);
  });

  it('puts the strip at the right in a wide window and at the bottom in a tall one', async () => {
    await teams();
    expect(tilesBox()?.className).toContain('fmv-wall-strip-right');
    expect(tilesBox()?.className).toContain('fmv-wall-minis-2');
    act(() => {
      Object.defineProperty(window, 'innerWidth', { configurable: true, value: 600 });
      Object.defineProperty(window, 'innerHeight', { configurable: true, value: 900 });
      window.dispatchEvent(new Event('resize'));
    });
    expect(tilesBox()?.className).toContain('fmv-wall-strip-bottom');
  });
});

describe('each tile (function 57; criterion 96)', () => {
  async function wallOf(...titles: number[]) {
    const a = await page('wall');
    openVideos();
    for (const i of titles) check(`Camera ${i.toString()}`);
    fireEvent.click(videosButton()); // closed
    return a;
  }

  it('shows the title, the state chip and the classification', async () => {
    list.current = [row(1), row(2, { state: 'stale', label: 'SECRET' })];
    await wallOf(1, 2);
    const [one, two] = tiles();
    expect(within(one as HTMLElement).getByText('Camera 1')).toBeDefined();
    expect(within(one as HTMLElement).getByText('Live')).toBeDefined();
    expect(within(one as HTMLElement).getByText('UNCLASSIFIED')).toBeDefined();
    expect(within(two as HTMLElement).getByText('Stale')).toBeDefined();
    expect(within(two as HTMLElement).getByText('SECRET')).toBeDefined();
  });

  it('pops out to the video window of its link and keeps playing', async () => {
    list.current = rows(2);
    const { ctx } = await wallOf(1, 2);
    fireEvent.click(within(tiles()[1] as HTMLElement).getByRole('button', { name: 'Pop out' }));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(ctx.windowOpens).toEqual([{ viewId: 'video', options: { key: 'video-link-2', params: { link: 'link-2' }, title: 'Camera 2' }, result: 'opened' }]);
    expect(tiles()).toHaveLength(2);
    expect(players.every((p) => !p.destroyed)).toBe(true);
    ctx.setWindowOpenResult('video-link-1', 'blocked');
    fireEvent.click(within(tiles()[0] as HTMLElement).getByRole('button', { name: 'Pop out' }));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(screen.getByText('The browser blocked the window; allow pop-ups for emcc.')).toBeDefined();
  });

  it('keeps a stopped stream\'s tile in its place, trying every 2 s', async () => {
    list.current = rows(3);
    await wallOf(1, 2, 3);
    await act(() => {
      players[1]?.handlers.get('error')?.('NetworkError', 'HttpStatusCodeInvalid', { code: 404, msg: 'Not Found' });
      return vi.advanceTimersByTimeAsync(0);
    });
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2', 'Camera 3']);
    expect(within(tiles()[1] as HTMLElement).getByText('The stream has stopped.')).toBeDefined();
    await act(() => vi.advanceTimersByTimeAsync(2000));
    expect(players).toHaveLength(4);
  });

  it('tries a 503 with Retry-After 7 again after 7 s, not before, saying "Server busy"', async () => {
    list.current = rows(1);
    await wallOf(1);
    await act(() => {
      players[0]?.handlers.get('error')?.('NetworkError', 'HttpStatusCodeInvalid', { code: 503, msg: 'Service Unavailable', retryAfter: 7 });
      return vi.advanceTimersByTimeAsync(0);
    });
    expect(screen.getByText('Server busy')).toBeDefined();
    await act(() => vi.advanceTimersByTimeAsync(6999));
    expect(players).toHaveLength(1);
    await act(() => vi.advanceTimersByTimeAsync(1));
    expect(players).toHaveLength(2);
  });

  it('says "You may not watch this stream." for a 403 and tries no more', async () => {
    list.current = rows(1);
    await wallOf(1);
    await act(() => {
      players[0]?.handlers.get('error')?.('NetworkError', 'HttpStatusCodeInvalid', { code: 403, msg: 'Forbidden' });
      return vi.advanceTimersByTimeAsync(60_000);
    });
    expect(screen.getByText('You may not watch this stream.')).toBeDefined();
    expect(players).toHaveLength(1);
  });

  it('keeps the tile of a link that leaves the list, saying so, until it comes back', async () => {
    list.current = rows(2);
    await wallOf(1, 2);
    list.current = [row(1)];
    await act(() => vi.advanceTimersByTimeAsync(2000));
    expect(tileTitles()).toEqual(['Camera 1', 'Link 2']);
    expect(within(tiles()[1] as HTMLElement).getByText('This stream is not in the FMV list.')).toBeDefined();
    expect(players[1]?.destroyed).toBe(true);
    list.current = rows(2);
    await act(() => vi.advanceTimersByTimeAsync(2000));
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2']);
    expect(players).toHaveLength(3);
  });
});

describe('what is kept (function 58; criterion 97)', () => {
  it('writes the document once, about 1 s after the last change', async () => {
    list.current = rows(3);
    const { ctx } = await page('wall');
    const put = vi.spyOn(ctx.userDocuments, 'put');
    openVideos();
    check('Camera 1');
    await act(() => vi.advanceTimersByTimeAsync(500));
    check('Camera 2');
    fireEvent.click(screen.getByRole('button', { name: 'Teams' }));
    await act(() => vi.advanceTimersByTimeAsync(999));
    expect(put).not.toHaveBeenCalled();
    await act(() => vi.advanceTimersByTimeAsync(1));
    expect(put).toHaveBeenCalledTimes(1);
    expect(put).toHaveBeenCalledWith('wall', {
      videos: [
        { link: 'link-1', name: 'Link 1' },
        { link: 'link-2', name: 'Link 2' },
      ],
      mode: 'teams',
      layout: 'auto',
      focus: null,
    });
  });

  it('tries a failed write again every 5 s, saying so, and clears the notice once one succeeds', async () => {
    list.current = rows(2);
    const { ctx } = await page('wall');
    const put = vi.spyOn(ctx.userDocuments, 'put');
    ctx.failUserDocuments(true);
    openVideos();
    check('Camera 1');
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(put).toHaveBeenCalledTimes(1);
    expect(screen.getByText(/^The wall's choices could not be saved: /)).toBeDefined();
    await act(() => vi.advanceTimersByTimeAsync(4999));
    expect(put).toHaveBeenCalledTimes(1);
    await act(() => vi.advanceTimersByTimeAsync(1));
    expect(put).toHaveBeenCalledTimes(2);
    ctx.failUserDocuments(false);
    await act(() => vi.advanceTimersByTimeAsync(5000));
    expect(put).toHaveBeenCalledTimes(3);
    expect(ctx.storedUserDocuments['wall']).toMatchObject({ videos: [{ link: 'link-1', name: 'Link 1' }] });
    expect(screen.queryByText(/could not be saved/)).toBeNull();
    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(put).toHaveBeenCalledTimes(3);
  });

  it('writes a newer choice in place of the failed one, and tries nothing more once the wall closes', async () => {
    list.current = rows(2);
    const { ctx, rendered } = await page('wall');
    const put = vi.spyOn(ctx.userDocuments, 'put');
    ctx.failUserDocuments(true);
    openVideos();
    check('Camera 1');
    await act(() => vi.advanceTimersByTimeAsync(1000));
    check('Camera 2');
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(put).toHaveBeenCalledTimes(2);
    expect(put).toHaveBeenLastCalledWith('wall', expect.objectContaining({ videos: [{ link: 'link-1', name: 'Link 1' }, { link: 'link-2', name: 'Link 2' }] }));
    rendered.unmount(); // closing writes the waiting retry at once
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(put).toHaveBeenCalledTimes(3);
    await act(() => vi.advanceTimersByTimeAsync(30_000));
    expect(put).toHaveBeenCalledTimes(3);
  });

  it('does not try an older choice again over a newer one that waits', async () => {
    list.current = rows(2);
    const { ctx } = await page('wall');
    const put = vi.spyOn(ctx.userDocuments, 'put');
    let fail: (e: Error) => void = () => undefined;
    put.mockImplementationOnce(() => new Promise((_resolve, reject) => { fail = reject; }));
    openVideos();
    check('Camera 1');
    await act(() => vi.advanceTimersByTimeAsync(1000)); // the first write is on its way
    check('Camera 2');
    await act(() => {
      fail(new Error('no answer from the server'));
      return vi.advanceTimersByTimeAsync(1000);
    });
    expect(put).toHaveBeenCalledTimes(2);
    await act(() => vi.advanceTimersByTimeAsync(10_000));
    expect(put).toHaveBeenCalledTimes(2);
    expect(ctx.storedUserDocuments['wall']).toMatchObject({ videos: [{ link: 'link-1' }, { link: 'link-2' }] });
  });

  it('lists the names first and asks only for a document that exists, so a first wall gets no 404 (the ITA\'s M12 T3)', async () => {
    let get: MockInstance | undefined;
    let names: MockInstance | undefined;
    const spy = (ctx: ReturnType<typeof createFakeContext>): void => {
      get = vi.spyOn(ctx.userDocuments, 'get');
      names = vi.spyOn(ctx.userDocuments, 'list');
    };
    list.current = rows(2);
    await page('wall', { before: spy });
    expect(names).toHaveBeenCalledTimes(1);
    expect(get).not.toHaveBeenCalled();
    expect(tiles()).toHaveLength(0);
    expect(screen.queryByText(/could not be read/)).toBeNull();
    cleanup();
    await page('wall', { doc: { videos: [{ link: 'link-1', name: 'Link 1' }], mode: 'grid', layout: 'auto', focus: null }, before: spy });
    expect(get).toHaveBeenCalledWith('wall');
    expect(tileTitles()).toEqual(['Camera 1']);
  });

  it('says the choices could not be read when the list fails, and shows an empty wall', async () => {
    await page('wall', {
      before: (ctx) => {
        ctx.failUserDocuments(true);
      },
    });
    expect(screen.getByText(/The wall's choices could not be read/)).toBeTruthy();
    expect(tiles()).toHaveLength(0);
  });

  it('restores the videos, the mode, the layout and the focus when the wall opens again', async () => {
    list.current = rows(4);
    const first = await page('wall', { settings: settingsWith(4) });
    openVideos();
    for (const i of [1, 2, 3]) check(`Camera ${i.toString()}`);
    fireEvent.change(screen.getByRole('combobox', { name: 'Layout' }), { target: { value: '1x3' } });
    fireEvent.click(screen.getByRole('button', { name: 'Teams' }));
    fireEvent.click(screen.getByRole('button', { name: 'Show Camera 2 large' }));
    first.rendered.unmount(); // closing writes at once
    const doc = first.ctx.storedUserDocuments['wall'];
    expect(doc).toEqual({ videos: [{ link: 'link-1', name: 'Link 1' }, { link: 'link-2', name: 'Link 2' }, { link: 'link-3', name: 'Link 3' }], mode: 'teams', layout: { columns: 1, rows: 3 }, focus: 'link-2' });
    cleanup();
    players.length = 0;
    await page('wall', { doc: doc as JsonValue });
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2', 'Camera 3']);
    expect(document.querySelector('.fmv-wall-focus')?.getAttribute('aria-label')).toBe('Camera 2');
    fireEvent.click(screen.getByRole('button', { name: 'Grid' }));
    expect(tilesBox()?.dataset['layout']).toBe('1x3');
  });

  it('matches a video whose link id is gone by its name, and writes the new id', async () => {
    list.current = [row(1), row(7, { name: 'Link 2', title: 'Camera 2 again' })];
    const { ctx } = await page('wall', { doc: { videos: [{ link: 'link-1', name: 'Link 1' }, { link: 'link-2', name: 'Link 2' }], mode: 'grid', layout: 'auto', focus: null } });
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2 again']);
    expect(players.map((p) => p.source.url.split('/').at(-1))).toEqual(['stream-1', 'stream-7']);
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(ctx.storedUserDocuments['wall']).toMatchObject({ videos: [{ link: 'link-1' }, { link: 'link-7', name: 'Link 2' }] });
  });

  it('ignores a broken document, and replaces it at the next change', async () => {
    list.current = rows(2);
    const { ctx } = await page('wall', { doc: { videos: 'all', mode: 'grid' } });
    expect(screen.getByText('No videos on the wall. Choose them under Videos.')).toBeDefined();
    await act(() => vi.advanceTimersByTimeAsync(2000));
    expect(ctx.storedUserDocuments['wall']).toEqual({ videos: 'all', mode: 'grid' }); // not written until a change
    openVideos();
    check('Camera 2');
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(ctx.storedUserDocuments['wall']).toEqual({ videos: [{ link: 'link-2', name: 'Link 2' }], mode: 'grid', layout: 'auto', focus: null });
  });

  it('shows the first ones of a document with more videos than the limit, and writes it so', async () => {
    list.current = rows(4);
    const doc = { videos: rows(4).map((r) => ({ link: r.link, name: r.name })), mode: 'grid', layout: { columns: 4, rows: 1 }, focus: 'link-4' };
    const { ctx } = await page('wall', { doc, settings: settingsWith(3) });
    expect(tileTitles()).toEqual(['Camera 1', 'Camera 2', 'Camera 3']);
    await act(() => vi.advanceTimersByTimeAsync(1000));
    expect(ctx.storedUserDocuments['wall']).toEqual({ videos: doc.videos.slice(0, 3), mode: 'grid', layout: 'auto', focus: null });
  });

  it('reads only the documents of its shape (V5)', () => {
    const good = { videos: [{ link: 'a', name: 'A' }], mode: 'teams', layout: { columns: 1, rows: 1 }, focus: 'a' };
    expect(parseWallDocument(good)).toEqual(good);
    for (const bad of [null, [], 'wall', { ...good, mode: 'list' }, { ...good, layout: { columns: 0, rows: 1 } }, { ...good, layout: 'big' }, { ...good, focus: 3 }, { ...good, videos: [{ link: 'a', name: 'A' }, { link: 'a', name: 'B' }] }, { ...good, videos: Array.from({ length: 5 }, (_, i) => ({ link: String(i), name: '' })) }, { ...good, layout: { columns: 5, rows: 1 } }]) {
      expect(parseWallDocument(bad as JsonValue)).toBeNull();
    }
  });
});

describe('without the right (function 59; criterion 98)', () => {
  it.each(['wall', 'video'] as const)('a %s window says "You may not watch FMV streams." and makes no request', async (viewId) => {
    list.current = rows(2);
    await page(viewId, { permissions: [], params: { link: 'link-1' }, doc: { videos: [{ link: 'link-1', name: 'Link 1' }], mode: 'grid', layout: 'auto', focus: null } });
    expect(screen.getByText('You may not watch FMV streams.')).toBeDefined();
    await act(() => vi.advanceTimersByTimeAsync(4000));
    expect(streamReads()).toBe(0);
    expect(players).toHaveLength(0);
  });
});

describe('the stream loader (Retry-After)', () => {
  it('reads Retry-After as whole seconds from 1 to 60, else 2', () => {
    expect([retryAfterSeconds('7'), retryAfterSeconds(' 7 '), retryAfterSeconds('600'), retryAfterSeconds('0')]).toEqual([7, 7, 60, 1]);
    expect([retryAfterSeconds(null), retryAfterSeconds(''), retryAfterSeconds('1.5'), retryAfterSeconds('-3'), retryAfterSeconds('Fri, 20 Dec 2026 10:00:00 GMT')]).toEqual([2, 2, 2, 2, 2]);
  });

  function loader(response: Response): { readonly errors: [string, StreamLoaderError][]; readonly chunks: number[]; readonly done: [number, number][]; readonly l: StreamLoader } {
    vi.stubGlobal('fetch', vi.fn(() => Promise.resolve(response)));
    const l = new StreamLoader();
    const errors: [string, StreamLoaderError][] = [];
    const chunks: number[] = [];
    const done: [number, number][] = [];
    l.onError = (type, info) => errors.push([type, info]);
    l.onDataArrival = (chunk) => chunks.push(chunk.byteLength);
    l.onComplete = (from, to) => done.push([from, to]);
    l.open({ url: '/api/plugins/fmv/stream/s' }, { from: 0 });
    return { errors, chunks, done, l };
  }

  it('gives a 503 with its Retry-After to mpegts.js\'s error', async () => {
    const { errors, l } = loader(new Response('busy', { status: 503, statusText: 'Service Unavailable', headers: { 'Retry-After': '7' } }));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(errors).toEqual([['HttpStatusCodeInvalid', { code: 503, msg: 'Service Unavailable', retryAfter: 7 }]]);
    expect(l.isWorking()).toBe(false);
  });

  it('gives another status without one', async () => {
    const { errors } = loader(new Response('no', { status: 403, statusText: 'Forbidden' }));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(errors).toEqual([['HttpStatusCodeInvalid', { code: 403, msg: 'Forbidden' }]]);
  });

  it('passes the body on as it arrives, and says when it ends', async () => {
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        controller.enqueue(new Uint8Array(188));
        controller.enqueue(new Uint8Array(376).subarray(188));
        controller.close();
      },
    });
    const { errors, chunks, done } = loader(new Response(body, { status: 200 }));
    await act(() => vi.advanceTimersByTimeAsync(0));
    expect(errors).toEqual([]);
    expect(chunks).toEqual([188, 188]);
    expect(done).toEqual([[0, 375]]);
  });
});
