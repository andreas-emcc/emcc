import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { POLL_MS } from '../monitor/rates.ts';
import { SettingsApi, type ServerStatus } from './api.ts';
import { ServerStatusLine } from './ServerStatusLine.tsx';

/** The status line: a live region named by its hidden "Plugin state:" prefix. */
const stateLine = () => screen.queryAllByRole('status').find((e) => e.textContent.startsWith('Plugin state: ')) ?? null;

const listing = (status: ServerStatus) => Response.json([
  { id: 'other', active: true, status: { state: 'FAILED', detail: 'not this one' } },
  { id: 'fmv', active: status.active, status: { state: status.state, detail: status.detail } },
]);

const OK: ServerStatus = { active: true, state: 'OK', detail: '' };
const NO_ENCODER: ServerStatus = { active: true, state: 'DEGRADED', detail: 'No encoder installed (ffmpeg not found)' };

async function tick(ms = 0) {
  await act(async () => { await vi.advanceTimersByTimeAsync(ms); });
}

describe('the plugin state on its Settings entry (M10, owner AJO A)', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => {
    cleanup();
    vi.useRealTimers();
  });

  it('shows nothing while the server part is OK', async () => {
    const doFetch = vi.fn<typeof fetch>(() => Promise.resolve(listing(OK)));
    render(<ServerStatusLine pluginId="fmv" api={new SettingsApi(doFetch)} initial={OK} />);
    await tick();
    expect(stateLine()).toBeNull();
    expect(doFetch.mock.calls[0]?.[0]).toBe('/api/plugins');
  });

  it('shows the Monitor\'s chip and detail when it is not OK, and follows it live', async () => {
    const doFetch = vi.fn<typeof fetch>(() => Promise.resolve(listing(NO_ENCODER)));
    render(<ServerStatusLine pluginId="fmv" api={new SettingsApi(doFetch)} initial={OK} />);
    await tick();
    const line = stateLine();
    expect(line?.textContent).toBe('Plugin state: DegradedNo encoder installed (ffmpeg not found)');

    doFetch.mockImplementation(() => Promise.resolve(listing(OK)));
    await tick(POLL_MS);
    expect(stateLine()).toBeNull();

    doFetch.mockImplementation(() => Promise.resolve(listing({ active: true, state: 'FAILED', detail: 'the worker failed' })));
    await tick(POLL_MS);
    expect(stateLine()?.textContent).toBe('Plugin state: Failedthe worker failed');
  });

  it('shows a disabled server part with its reason, from the state read at the start', () => {
    const doFetch = vi.fn<typeof fetch>(() => new Promise<Response>(() => { /* never answers */ }));
    render(<ServerStatusLine pluginId="fmv" api={new SettingsApi(doFetch)} initial={{ active: false, state: 'OK', detail: 'disabled by the admin' }} />);
    expect(stateLine()?.textContent).toBe('Plugin state: Disableddisabled by the admin');
  });

  it('keeps the last state when an ask fails, and asks no more once it is gone', async () => {
    const doFetch = vi.fn<typeof fetch>(() => Promise.resolve(listing(NO_ENCODER)));
    const view = render(<ServerStatusLine pluginId="fmv" api={new SettingsApi(doFetch)} initial={undefined} />);
    await tick();
    doFetch.mockImplementation(() => Promise.resolve(new Response('', { status: 500 })));
    await tick(POLL_MS);
    expect(stateLine()?.textContent).toContain('No encoder installed');

    view.unmount();
    const asked = doFetch.mock.calls.length;
    await tick(POLL_MS * 3);
    expect(doFetch.mock.calls.length).toBe(asked);
  });

  it('reads the plugin\'s own entry, and refuses a list without it', async () => {
    const api = new SettingsApi(vi.fn<typeof fetch>(() => Promise.resolve(listing(NO_ENCODER))));
    expect(await api.serverStatus('fmv')).toEqual({ ok: true, value: NO_ENCODER });
    expect(await api.serverStatus('nobody')).toMatchObject({ ok: false, message: 'The server\'s list of plugins has no status for this plugin.' });
    const odd = new SettingsApi(vi.fn<typeof fetch>(() => Promise.resolve(Response.json([{ id: 'fmv', active: 'yes', status: {} }]))));
    expect((await odd.serverStatus('fmv')).ok).toBe(false);
  });
});
