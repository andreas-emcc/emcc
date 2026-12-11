import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settingsServices } from '../../testing/fakes.ts';
import { settingsEntries } from './entries.ts';
import { TransferEntry } from './TransferEntry.tsx';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const FILE = '{"format":"emcc-settings/1","plugins":{"cot":{"version":"1.4.0","settings":{"port":8087}}}}';
const REPORT = {
  applied: 3,
  skipped: [{ where: 'ghost', setting: 'host', reason: 'not-installed', detail: 'the plugin ghost is not installed here' }],
  warnings: ['plugin cot, /links/0/credential: the TLS credential "tak" is not in settings/credentials/ here'],
};

function show(doFetch: typeof fetch, panelsUnsaved = false) {
  const services = settingsServices(doFetch);
  render(<TransferEntry services={services} panelsUnsaved={panelsUnsaved} />);
  return services;
}

/** Chooses `text` as the file in the hidden picker. */
function choose(text: string, name = 'emcc-settings-2026-11-24.json') {
  const picker = document.querySelector<HTMLInputElement>('input[type="file"]');
  if (picker === null) throw new Error('no file picker');
  fireEvent.change(picker, { target: { files: [new File([text], name, { type: 'application/json' })] } });
}

describe('Settings › Export and import (ADR-0065, M10 C2)', () => {
  it('is an entry of its own, after Labeling', () => {
    const own = settingsEntries([]).map((e) => e.label);
    expect(own.slice(own.indexOf('Labeling'), own.indexOf('Labeling') + 2)).toEqual(['Labeling', 'Export and import']);
  });

  it('exports the server\'s file as a download under the name the server gives it, its text as sent', async () => {
    const doFetch = vi.fn<typeof fetch>(() => Promise.resolve(new Response(FILE, {
      headers: { 'Content-Type': 'application/json', 'Content-Disposition': 'attachment; filename="emcc-settings-2026-11-24.json"' },
    })));
    const made: Blob[] = [];
    vi.spyOn(URL, 'createObjectURL').mockImplementation((blob) => { made.push(blob as Blob); return 'blob:settings'; });
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => undefined);
    const clicked = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) {
      expect(this.download).toBe('emcc-settings-2026-11-24.json');
      expect(this.href).toBe('blob:settings');
    });
    show(doFetch);

    fireEvent.click(screen.getByRole('button', { name: 'Export' }));

    expect(await screen.findByText('Exported to emcc-settings-2026-11-24.json.')).toBeTruthy();
    expect(doFetch).toHaveBeenCalledWith('/api/settings/export', expect.objectContaining({ method: 'GET' }));
    expect(clicked).toHaveBeenCalledOnce();
    expect(await made[0]?.text()).toBe(FILE);
  });

  it('asks once before it imports, then shows the report: the count, each skipped setting and why, the warnings', async () => {
    const doFetch = vi.fn<typeof fetch>(() => Promise.resolve(Response.json(REPORT)));
    show(doFetch);
    fireEvent.click(screen.getByRole('button', { name: 'Import…' }));
    choose(FILE);

    const dialog = within(screen.getByRole('alertdialog', { name: 'Import settings' }));
    expect(dialog.getByText(/Import the settings in emcc-settings-2026-11-24\.json\?/)).toBeTruthy();
    expect(doFetch).not.toHaveBeenCalled();
    fireEvent.click(dialog.getByRole('button', { name: 'Import' }));

    expect(await screen.findByText(/Applied: 3 settings\. Skipped: 1 setting\./)).toBeTruthy();
    expect(doFetch).toHaveBeenCalledWith('/api/settings/import', expect.objectContaining({ method: 'POST', body: FILE }));
    expect(within(screen.getByRole('list', { name: 'Skipped settings' })).getByRole('listitem').textContent)
      .toBe('ghost › host: not installed here. the plugin ghost is not installed here');
    expect(within(screen.getByRole('list', { name: 'Warnings' })).getByRole('listitem').textContent).toContain('"tak"');
  });

  it('imports nothing when the admin cancels', () => {
    const doFetch = vi.fn<typeof fetch>(() => Promise.resolve(Response.json(REPORT)));
    show(doFetch);
    fireEvent.click(screen.getByRole('button', { name: 'Import…' }));
    choose(FILE);
    fireEvent.click(within(screen.getByRole('alertdialog', { name: 'Import settings' })).getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('alertdialog', { name: 'Import settings' })).toBeNull();
    expect(doFetch).not.toHaveBeenCalled();
  });

  it('says why the server refused a file whole', async () => {
    show(vi.fn<typeof fetch>(() => Promise.resolve(Response.json(
      { problems: [{ path: '', problem: 'the file is of a newer format (emcc-settings/2) than this emcc reads (emcc-settings/1)' }] },
      { status: 400 }))));
    fireEvent.click(screen.getByRole('button', { name: 'Import…' }));
    choose('{"format":"emcc-settings/2"}');
    fireEvent.click(within(screen.getByRole('alertdialog', { name: 'Import settings' })).getByRole('button', { name: 'Import' }));
    await waitFor(() => {
      expect(screen.getByText(/The server refused the file; nothing was changed\. the file is of a newer format/)).toBeTruthy();
    });
  });

  it('asks to save or discard unsaved changes before an import', () => {
    const doFetch = vi.fn<typeof fetch>();
    const services = show(doFetch);
    act(() => { services.drafts.edit('plugin/cot', { port: 8087 }, { port: 1 }); });
    const picker = document.querySelector<HTMLInputElement>('input[type="file"]');
    const opened = vi.spyOn(picker as HTMLInputElement, 'click');
    fireEvent.click(screen.getByRole('button', { name: 'Import…' }));
    expect(screen.getByText('Save or discard the unsaved changes first.')).toBeTruthy();
    expect(opened).not.toHaveBeenCalled();
  });
});
