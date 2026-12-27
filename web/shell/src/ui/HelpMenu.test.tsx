import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { HelpMenu } from './HelpMenu.tsx';
import { helpItems, versionLine } from './help.ts';
import { ShellStore } from './store.ts';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const health = (extra: object) => vi.fn<typeof fetch>(() => Promise.resolve(Response.json({ status: 'UP', ecore: 'RUNNING', ...extra })));
const show = (doFetch: typeof fetch) => render(<HelpMenu store={new ShellStore()} doFetch={doFetch} />);

describe('the help menu (M9 RC2, owner ACQ; M10 C3)', () => {
  it('says the release, a build from a changed tree, and a developer run', () => {
    expect(versionLine({ name: 'M9-RC1', date: '2026-11-18', commit: 'ea32e90f', dirty: false, sdk: '1.9.0' }))
      .toBe('emcc M9-RC1 · 2026-11-18 · ea32e90f');
    expect(versionLine({ name: 'M9-RC1', date: '2026-11-18', commit: 'ea32e90f', dirty: true }))
      .toBe('emcc M9-RC1 · 2026-11-18 · ea32e90f · uncommitted changes');
    expect(versionLine({ name: 'dev', sdk: '1.9.0' })).toBe('emcc · dev build · SDK 1.9.0');
    expect(versionLine(undefined)).toBe('emcc · version not known');
  });

  it('keeps its items in a list: Status, then the manual and the licences, each disabled without them or before the answer', () => {
    expect(helpItems({ manual: true, adminManual: true, licences: true })).toEqual([
      { id: 'status', label: 'Status', group: 'status' },
      { id: 'manual', label: 'Manual', group: 'docs' },
      { id: 'admin-manual', label: 'Administrators manual', group: 'docs' },
      { id: 'licences', label: 'Licences', group: 'docs' },
    ]);
    expect(helpItems({}, false)).toEqual([
      { id: 'manual', label: 'Manual not installed', group: 'docs', disabled: true },
      { id: 'admin-manual', label: 'Administrators manual not installed', group: 'docs', disabled: true },
      { id: 'licences', label: 'Licences not installed', group: 'docs', disabled: true },
    ]);
    expect(helpItems({ manual: true, adminManual: false, licences: true }).map((i) => i.label), 'owner AMH A: each on its own')
      .toEqual(['Status', 'Manual', 'Administrators manual not installed', 'Licences']);
    expect(helpItems(null).map((i) => [i.label, i.disabled === true]))
      .toEqual([['Status', false], ['Manual', true], ['Administrators manual', true], ['Licences', true]]);
  });

  it('opens from the "?" button, shows the version only inside, and opens the manual and the licences in a new tab', async () => {
    const doFetch = health({ version: { name: 'M9-RC1', date: '2026-11-18', commit: 'ea32e90f', dirty: false, sdk: '1.9.0' }, manual: true, adminManual: true, licences: true });
    const opened = vi.spyOn(window, 'open').mockImplementation(() => null);
    show(doFetch);
    expect(screen.queryByText(/M9-RC1/)).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Help' }));
    const menu = within(screen.getByRole('dialog', { name: 'Help' }));
    expect(await menu.findByText('emcc M9-RC1 · 2026-11-18 · ea32e90f')).toBeTruthy();
    expect(doFetch).toHaveBeenCalledWith('/api/health', expect.anything());
    expect(document.activeElement, 'the first item has the focus').toBe(menu.getByRole('menuitem', { name: 'Status' }));

    fireEvent.click(menu.getByRole('menuitem', { name: 'Manual' }));
    expect(opened).toHaveBeenCalledWith('/manual/', '_blank', 'noopener');
    expect(screen.queryByRole('dialog', { name: 'Help' })).toBeNull();
    expect(document.activeElement).toBe(screen.getByRole('button', { name: 'Help' }));

    fireEvent.click(screen.getByRole('button', { name: 'Help' }));
    // Each opening asks again, and the items stay disabled until the answer: a click before it does nothing.
    const licences = await screen.findByRole<HTMLButtonElement>('menuitem', { name: 'Licences' });
    await waitFor(() => { expect(licences.disabled).toBe(false); });
    fireEvent.click(licences);
    expect(opened).toHaveBeenLastCalledWith('/licences', '_blank', 'noopener');

    fireEvent.click(screen.getByRole('button', { name: 'Help' }));
    const admin = await screen.findByRole<HTMLButtonElement>('menuitem', { name: 'Administrators manual' });
    await waitFor(() => { expect(admin.disabled).toBe(false); });
    fireEvent.click(admin);
    expect(opened, 'owner AMH A').toHaveBeenLastCalledWith('/manual/admin/', '_blank', 'noopener');
    expect(screen.queryByRole('dialog', { name: 'Help' })).toBeNull();
  });

  it('gives the focus back to the button also when an item is chosen in the instant the answer is drawn', async () => {
    vi.spyOn(window, 'open').mockImplementation(() => null);
    show(health({ version: { name: 'M9-RC1' }, manual: true }));
    fireEvent.click(screen.getByRole('button', { name: 'Help' }));
    const dialog = screen.getByRole('dialog', { name: 'Help' });
    // In the microtask after React's commit of the answer, before any of its scheduled work has run: no user is that
    // fast, but a loaded test run is. The menu's focus step for that commit must be done by then.
    await new Promise<void>((resolve) => {
      const observer = new MutationObserver(() => {
        const manual = within(dialog).queryByRole<HTMLButtonElement>('menuitem', { name: 'Manual' });
        if (manual === null || manual.disabled) return;
        observer.disconnect();
        fireEvent.click(manual);
        resolve();
      });
      observer.observe(dialog, { subtree: true, childList: true, attributes: true });
    });
    expect(screen.queryByRole('dialog', { name: 'Help' })).toBeNull();
    expect(document.activeElement, 'not left on the page').toBe(screen.getByRole('button', { name: 'Help' }));
  });

  it('says the manual and the licences are not installed on a developer run, and closes on Escape', async () => {
    show(health({ version: { name: 'dev', sdk: '1.9.0' }, manual: false, licences: false }));
    fireEvent.click(screen.getByRole('button', { name: 'Help' }));
    const menu = within(screen.getByRole('dialog', { name: 'Help' }));
    expect((await menu.findByRole<HTMLButtonElement>('menuitem', { name: 'Manual not installed' })).disabled).toBe(true);
    expect(menu.getByRole<HTMLButtonElement>('menuitem', { name: 'Administrators manual not installed' }).disabled).toBe(true);
    expect(menu.getByRole<HTMLButtonElement>('menuitem', { name: 'Licences not installed' }).disabled).toBe(true);
    expect(menu.getByText('emcc · dev build · SDK 1.9.0')).toBeTruthy();
    await waitFor(() => { expect(screen.getByRole('dialog', { name: 'Help' }).contains(document.activeElement)).toBe(true); });

    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    expect(screen.queryByRole('dialog', { name: 'Help' })).toBeNull();
  });

  it('offers Status at once, before the server answers, and shows it in a pop-over of its own', () => {
    show(vi.fn<typeof fetch>(() => new Promise<Response>(() => undefined)));
    fireEvent.click(screen.getByRole('button', { name: 'Help' }));
    const menu = within(screen.getByRole('dialog', { name: 'Help' }));
    expect(menu.getByText('Loading…')).toBeTruthy();
    expect(menu.getByRole<HTMLButtonElement>('menuitem', { name: 'Manual' }).disabled).toBe(true);
    fireEvent.click(menu.getByRole('menuitem', { name: 'Status' }));
    expect(screen.queryByRole('dialog', { name: 'Help' })).toBeNull();
    const status = within(screen.getByRole('dialog', { name: 'Status' }));
    expect(status.getByRole('status', { name: 'Live picture' })).toBeTruthy();
    expect(status.getByRole('button', { name: 'Close' })).toBeTruthy();
  });

  it('says the version is not known when the server does not answer', async () => {
    show(vi.fn<typeof fetch>(() => Promise.reject(new Error('offline'))));
    fireEvent.click(screen.getByRole('button', { name: 'Help' }));
    expect(await screen.findByText('emcc · version not known')).toBeTruthy();
    expect(screen.getByRole<HTMLButtonElement>('menuitem', { name: 'Manual not installed' }).disabled).toBe(true);
  });
});
