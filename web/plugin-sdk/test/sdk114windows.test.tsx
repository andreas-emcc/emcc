// @vitest-environment jsdom
// SDK 1.14.0 (CR-0068 parts 1 and 6, owner AUM A; ADR-0072): the window API, its checks and the
// test kit's fake windows; Notice's `live`.
import { cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import {
  Notice,
  WINDOW_MESSAGE_MAX,
  WINDOW_OPEN_SIZE,
  WINDOW_PARAMS_MAX,
  windowKeyProblem,
  windowMessageProblem,
  windowParamsProblem,
  windowViewProblem,
  type JsonValue,
  type WindowView,
  type WindowViewProps,
} from '../src/index.ts';
import { createFakeContext, windowViewProps } from '../src/testing/index.ts';

afterEach(cleanup);

const Wall = (props: WindowViewProps) => <p>{`wall ${props.windowKey}`}</p>;
const wall: WindowView = { id: 'wall', title: 'FMV wall', component: Wall };
const video: WindowView = { id: 'video', title: 'FMV video', component: () => null };

describe('the window API (SDK 1.14.0)', () => {
  it('has the CR\'s limits', () => {
    expect(Object.isFrozen(WINDOW_OPEN_SIZE)).toBe(true);
    expect(WINDOW_PARAMS_MAX).toBe(4_096);
    expect(WINDOW_MESSAGE_MAX).toBe(65_536);
    expect(WINDOW_OPEN_SIZE).toEqual({ width: 960, height: 600 });
  });

  it('checks a view\'s id and title, once per plugin', () => {
    expect(windowViewProblem(wall, new Set())).toBeNull();
    expect(windowViewProblem({ ...wall, id: 'a'.repeat(32) }, new Set())).toBeNull();
    expect(windowViewProblem({ ...wall, id: 'a'.repeat(33) }, new Set())).toMatch(/at most 32/);
    for (const id of ['Wall', 'wall_2', '-wall', 'wall-', '2wall', '']) expect(windowViewProblem({ ...wall, id }, new Set()), id).not.toBeNull();
    expect(windowViewProblem({ ...wall, title: '' }, new Set())).toMatch(/title/);
    expect(windowViewProblem({ ...wall, title: 'x'.repeat(65) }, new Set())).toMatch(/title/);
    expect(windowViewProblem(wall, new Set(['wall']))).toMatch(/already/);
  });

  it('checks a key: 1 to 64 letters, digits, ".", "_" or "-"', () => {
    for (const key of ['wall', 'video-3f2a.b_C', 'x'.repeat(64)]) expect(windowKeyProblem(key), key).toBeNull();
    for (const key of ['', 'x'.repeat(65), 'a b', 'a/b', 'vidéo', 'a:b']) expect(windowKeyProblem(key), key).not.toBeNull();
  });

  it('counts parameters and messages as compact UTF-8 JSON', () => {
    const fits = { s: 'x'.repeat(WINDOW_PARAMS_MAX - 8) }; // {"s":"…"} is 8 bytes besides the text
    expect(windowParamsProblem(fits)).toBeNull();
    expect(windowParamsProblem({ s: 'x'.repeat(WINDOW_PARAMS_MAX - 7) })).toMatch(/4097 bytes/);
    expect(windowParamsProblem({ s: 'é'.repeat(2_044) })).toBeNull(); // 2 bytes each: 4 088 + 8 = 4 096
    expect(windowParamsProblem({ s: 'é'.repeat(2_045) })).not.toBeNull();
    expect(windowParamsProblem([] as unknown as { readonly [k: string]: JsonValue })).toMatch(/object/);
    expect(windowMessageProblem('x'.repeat(WINDOW_MESSAGE_MAX - 2))).toBeNull();
    expect(windowMessageProblem('x'.repeat(WINDOW_MESSAGE_MAX - 1))).not.toBeNull();
  });
});

describe('the fake windows (SDK 1.14.0 test kit)', () => {
  it('keeps the views added, and refuses a bad or repeated one', () => {
    const ctx = createFakeContext({ pluginId: 'fmv' });
    const remove = ctx.windows.addView(wall);
    ctx.windows.addView(video);
    expect(ctx.windowViews.map((v) => v.id)).toEqual(['wall', 'video']);
    expect(() => ctx.windows.addView(wall)).toThrow(/already/);
    expect(() => ctx.windows.addView({ ...wall, id: 'Wall' })).toThrow();
    remove();
    expect(ctx.windowViews.map((v) => v.id)).toEqual(['video']);
    expect(ctx.windows.current).toBeNull();
  });

  it('opens, then focuses by key, until the user closes the window; a policy blocks', async () => {
    const ctx = createFakeContext({ pluginId: 'fmv' });
    ctx.windows.addView(wall);
    ctx.windows.addView(video);
    expect(await ctx.windows.open('wall', { key: 'wall' })).toBe('opened');
    expect(await ctx.windows.open('wall', { key: 'wall' })).toBe('focused');
    ctx.closeWindow('wall');
    expect(await ctx.windows.open('wall', { key: 'wall' })).toBe('opened');
    ctx.setWindowOpenResult('video-1', 'blocked');
    expect(await ctx.windows.open('video', { key: 'video-1', params: { link: '1' } })).toBe('blocked');
    ctx.setWindowOpenResult('video-1', null);
    expect(await ctx.windows.open('video', { key: 'video-1', params: { link: '1' } })).toBe('opened');
    ctx.setWindowOpenResult('video-2', 'focused');
    expect(await ctx.windows.open('video', { key: 'video-2' })).toBe('focused');
    ctx.setWindowOpenResult('video-2', null);
    expect(await ctx.windows.open('video', { key: 'video-2' }), 'a policy\'s focused does not mark it open').toBe('opened');
    expect(ctx.windowOpens.slice(0, 5).map((o) => [o.viewId, o.options.key, o.result])).toEqual([
      ['wall', 'wall', 'opened'], ['wall', 'wall', 'focused'], ['wall', 'wall', 'opened'], ['video', 'video-1', 'blocked'], ['video', 'video-1', 'opened'],
    ]);
  });

  it('throws for an unknown view, a bad key or parameters too large, and records nothing', () => {
    const ctx = createFakeContext({ pluginId: 'fmv' });
    ctx.windows.addView(video);
    expect(() => ctx.windows.open('wall', { key: 'wall' })).toThrow(/no window view/);
    expect(() => ctx.windows.open('video', { key: 'a b' })).toThrow(/window key/);
    expect(() => ctx.windows.open('video', { key: 'v', params: { s: 'x'.repeat(WINDOW_PARAMS_MAX) } })).toThrow(/bytes/);
    expect(ctx.windowOpens).toEqual([]);
  });

  it('records posts, delivers messages with the sender\'s key, and refuses a message too large', () => {
    const ctx = createFakeContext({ pluginId: 'fmv' });
    const got: [JsonValue, string | null][] = [];
    const stop = ctx.windows.onMessage((message, from) => got.push([message, from.key]));
    ctx.windows.post({ focus: 'link-2' });
    expect(ctx.windowPosts).toEqual([{ focus: 'link-2' }]);
    expect(() => ctx.windows.post('x'.repeat(WINDOW_MESSAGE_MAX))).toThrow(/bytes/);
    ctx.deliverWindowMessage({ closed: true }, 'video-1');
    ctx.deliverWindowMessage('hello', null);
    stop();
    ctx.deliverWindowMessage('unheard', null);
    expect(got).toEqual([[{ closed: true }, 'video-1'], ['hello', null]]);
  });

  it('is a window page with windowPage, and gives the view its props', () => {
    const ctx = createFakeContext({ pluginId: 'fmv', windowPage: { viewId: 'wall', key: 'wall', params: { mode: 'grid' } } });
    expect(ctx.windows.current).toEqual({ viewId: 'wall', key: 'wall', params: { mode: 'grid' } });
    const titles: string[] = [];
    const props = windowViewProps(ctx, titles);
    props.setTitle('Wall of 4');
    expect(titles).toEqual(['Wall of 4']);
    const page = render(<Wall {...props} />);
    expect(page.getByText('wall wall')).toBeTruthy();
    expect(() => windowViewProps(createFakeContext())).toThrow(/window page/);
    expect(() => createFakeContext({ windowPage: { viewId: 'wall', key: 'a b', params: {} } })).toThrow(/window key/);
  });
});

describe('Notice live (SDK 1.14.0, CR-0068 part 6)', () => {
  it('is a live region by default: status, or alert for an error', () => {
    const page = render(
      <>
        <Notice>Info</Notice>
        <Notice severity="warning">Warn</Notice>
        <Notice severity="error">Err</Notice>
      </>,
    );
    expect(page.getByText('Info').getAttribute('role')).toBe('status');
    expect(page.getByText('Warn').getAttribute('role')).toBe('status');
    expect(page.getByText('Err').getAttribute('role')).toBe('alert');
  });

  it('has no role, aria-live or aria-atomic with live={false}, for every severity', () => {
    const page = render(
      <>
        <Notice live={false}>Info</Notice>
        <Notice live={false} severity="warning">Warn</Notice>
        <Notice live={false} severity="error">Err</Notice>
      </>,
    );
    for (const text of ['Info', 'Warn', 'Err']) {
      const el = page.getByText(text);
      expect(el.hasAttribute('role'), text).toBe(false);
      expect(el.hasAttribute('aria-live'), text).toBe(false);
      expect(el.hasAttribute('aria-atomic'), text).toBe(false);
      expect(el.className).toContain('emc2-notice');
    }
  });
});
