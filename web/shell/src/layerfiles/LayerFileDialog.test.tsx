import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { LayerFilesApi, sentence, type ImportPreview } from './api.ts';
import { LayerFileDialogs } from './dialogs.ts';
import { LayerFileDialogView } from './LayerFileDialog.tsx';
import { POLL_MS } from './texts.ts';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.useRealTimers();
});

const LAYER = '0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f01';
const SUMMARY = { name: 'Patrol', fileName: 'Patrol.emcc-layer.json', objects: 2, highestClassification: [{ policy: 'NATO', classification: 'RESTRICTED' }] };
const PREVIEW: ImportPreview = {
  layerName: 'Patrol', objects: 2, highestClassification: [{ policy: 'NATO', classification: 'RESTRICTED' }],
  warnings: ['Plugins not installed here: draw-symbols. Their data is kept untouched.'],
  copy: { refusal: null, externalRefsDropped: 1 },
  keepIds: { refusal: null, otherLayersIds: [], hiddenIds: 0, layerExists: true, created: 0, changed: 1, unchanged: 1, removed: 1, externalRefsDropped: 0 },
};

type Route = (url: string, init: RequestInit | undefined) => Response | undefined;

function show(route: Route) {
  const calls: { url: string; method: string; body: unknown }[] = [];
  const doFetch = vi.fn((input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    calls.push({ url, method: init?.method ?? 'GET', body: init?.body });
    return Promise.resolve(route(url, init) ?? new Response(null, { status: 404 }));
  });
  const dialogs = new LayerFileDialogs();
  render(<LayerFileDialogView dialogs={dialogs} api={new LayerFilesApi(doFetch as unknown as typeof fetch)} />);
  return { dialogs, calls };
}

function choose(text = '{"format":"emcc-layer"}', name = 'Patrol.emcc-layer.json') {
  const picker = document.querySelector<HTMLInputElement>('input[type="file"]');
  if (picker === null) throw new Error('no file picker');
  fireEvent.change(picker, { target: { files: [new File([text], name, { type: 'application/json' })] } });
}

describe('the export dialog', () => {
  it('shows the count and the highest classification, then saves the file under its name', async () => {
    const created = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:x');
    vi.spyOn(URL, 'revokeObjectURL').mockReturnValue(undefined);
    const clicked = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockReturnValue(undefined);
    const { dialogs, calls } = show((url) => (url.endsWith('/export/summary') ? Response.json(SUMMARY)
      : url.endsWith('/export') ? new Response('{"format":"emcc-layer"}') : undefined));

    act(() => { dialogs.openExport(LAYER); });

    const dialog = await screen.findByRole('dialog', { name: 'Export layer' });
    await within(dialog).findByText('Patrol');
    expect(dialog.textContent).toContain('2 objects');
    expect(dialog.textContent).toContain('Highest classification: NATO RESTRICTED.');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Export' }));
    await within(dialog).findByText('Saved as Patrol.emcc-layer.json.');
    expect(created).toHaveBeenCalledOnce();
    expect(clicked).toHaveBeenCalledOnce();
    expect(calls.map((c) => c.url)).toEqual([`/api/layers/${LAYER}/export/summary`, `/api/layers/${LAYER}/export`]);
    fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }));
    expect(dialogs.current()).toBeNull();
  });

  it('says when the layer is not there, and offers no export', async () => {
    const { dialogs } = show(() => Response.json({ problems: [{ path: '', problem: 'no layer with id x' }], count: 1 }, { status: 404 }));

    act(() => { dialogs.openExport(LAYER); });

    const dialog = await screen.findByRole('dialog', { name: 'Export layer' });
    await within(dialog).findByText('No layer with id x.');
    expect(within(dialog).getByRole('button', { name: 'Export' })).toHaveProperty('disabled', true);
  });
});

describe('the import dialog', () => {
  it('checks the chosen file, shows the preview and the modes, starts the job and follows it to its end', async () => {
    let polls = 0;
    const { dialogs, calls } = show((url, init) => {
      if (url.startsWith('/api/layers/import/check')) return Response.json(PREVIEW);
      if (url.startsWith('/api/layers/import?') && init?.method === 'POST') return Response.json({ job: 'j1', layerId: LAYER, changes: 3 }, { status: 202 });
      if (url === '/api/layers/import/j1') {
        polls++;
        return Response.json({ job: 'j1', state: polls < 2 ? 'running' : 'done', mode: 'keep-ids', layerId: LAYER, total: 3,
          applied: polls < 2 ? 1 : 3, created: 0, updated: 1, deleted: 1, message: null });
      }
      return undefined;
    });

    act(() => { dialogs.openImport('core.view'); });
    const dialog = await screen.findByRole('dialog', { name: 'Import layer' });
    expect(within(dialog).queryByRole('button', { name: 'Import' })).toBeNull();
    choose();

    await within(dialog).findByText('Patrol');
    expect(calls[0]?.url).toBe('/api/layers/import/check?workspace=core.view');
    expect(within(dialog).getByRole('list', { name: 'Warnings' }).textContent).toContain('draw-symbols');
    const copy = within(dialog).getByRole('radio', { name: 'A copy: a new layer with new ids.' });
    expect(copy).toHaveProperty('checked', true);
    expect(dialog.textContent).toContain('Creates a new layer and 2 objects. 1 external identity dropped, since they must be unique.');
    expect(dialog.textContent).toContain('Updates the layer: 0 new objects, 1 changed object, 1 unchanged object, 1 object removed.');
    fireEvent.click(within(dialog).getByRole('radio', { name: 'The ids kept: importing again updates the layer.' }));
    expect(within(dialog).getByText('1 object of the layer that the file lacks will be deleted.')).toBeTruthy();

    fireEvent.click(within(dialog).getByRole('button', { name: 'Import' }));
    await within(dialog).findByText(/1 of 3 changes applied/, undefined, { timeout: 2000 });
    await within(dialog).findByText(/Imported Patrol: 0 objects created, 1 updated, 1 deleted/, undefined, { timeout: POLL_MS * 4 });
    expect(calls.find((c) => c.method === 'POST' && c.url.startsWith('/api/layers/import?'))?.url)
      .toBe('/api/layers/import?workspace=core.view&mode=keep-ids');
    expect(within(dialog).getByRole('button', { name: 'Close' })).toBeTruthy();
  });

  it('lists the problems of a file refused whole and lets another be chosen', async () => {
    const { dialogs } = show(() => Response.json({ problems: [{ path: '/formatVersion', problem: 'newer' }, { path: '/objects/0', problem: 'bad' }], count: 150 }, { status: 400 }));

    act(() => { dialogs.openImport('core.view'); });
    const dialog = await screen.findByRole('dialog', { name: 'Import layer' });
    choose();

    await within(dialog).findByText('The file was refused; nothing was changed.');
    const problems = within(dialog).getByRole('list', { name: 'Problems' });
    expect(problems.textContent).toContain('/formatVersion: newer');
    expect(problems.textContent).toContain('and 148 more problems');
    expect(within(dialog).getByRole('button', { name: 'Choose file…' })).toHaveProperty('disabled', false);
  });

  it('says that there may be more problems when the check stopped at its limit (SEC-062)', async () => {
    const { dialogs } = show(() => Response.json({ problems: [{ path: '/objects/0/id', problem: 'bad' }], count: 100, more: true }, { status: 400 }));

    act(() => { dialogs.openImport('core.view'); });
    const dialog = await screen.findByRole('dialog', { name: 'Import layer' });
    choose();

    const problems = await within(dialog).findByRole('list', { name: 'Problems' });
    expect(problems.textContent).toContain('and more problems: the check stopped here');
    expect(problems.textContent).not.toContain('99 more');
  });

  it('shows the refusal the server gives before it reads the file (SEC-062)', async () => {
    const { dialogs } = show(() => Response.json({ problems: [{ path: '', problem: 'a check or an import of yours is running; try again when it ends' }], count: 1 }, { status: 429 }));

    act(() => { dialogs.openImport('core.view'); });
    const dialog = await screen.findByRole('dialog', { name: 'Import layer' });
    choose();

    await within(dialog).findByText('A check or an import of yours is running; try again when it ends.');
  });

  it('offers no refused mode, and says why', async () => {
    const refused: ImportPreview = { ...PREVIEW, copy: { refusal: 'changing a layer needs the permission layers.edit', externalRefsDropped: 0 },
      keepIds: { ...PREVIEW.keepIds, refusal: '1 object of the file is an object of another layer', otherLayersIds: ['0193b6a0-0000-7000-8000-000000000001'] } };
    const { dialogs } = show(() => Response.json(refused));

    act(() => { dialogs.openImport('core.view'); });
    const dialog = await screen.findByRole('dialog', { name: 'Import layer' });
    choose();

    await within(dialog).findByText('Changing a layer needs the permission layers.edit.');
    expect(within(dialog).getByRole('radio', { name: 'A copy: a new layer with new ids.' })).toHaveProperty('disabled', true);
    expect(within(dialog).getByRole('list', { name: 'Objects of other layers' }).textContent).toContain('0193b6a0-0000-7000-8000-000000000001');
    expect(within(dialog).getByRole('button', { name: 'Import' })).toHaveProperty('disabled', true);
  });

  it('says why a start is refused, and that a stopped job is completed by importing again with the ids kept', async () => {
    const { dialogs } = show((url, init) => {
      if (url.startsWith('/api/layers/import/check')) return Response.json(PREVIEW);
      if (init?.method === 'POST') return Response.json({ job: 'j2', layerId: LAYER, changes: 3 }, { status: 202 });
      return Response.json({ job: 'j2', state: 'failed', mode: 'keep-ids', layerId: LAYER, total: 3, applied: 1, created: 0, updated: 0, deleted: 0,
        message: 'the store refused a change (STORE_UNAVAILABLE): away' });
    });
    act(() => { dialogs.openImport('core.view'); });
    const dialog = await screen.findByRole('dialog', { name: 'Import layer' });
    choose();
    await within(dialog).findByText('Patrol');
    fireEvent.click(within(dialog).getByRole('radio', { name: 'The ids kept: importing again updates the layer.' }));
    fireEvent.click(within(dialog).getByRole('button', { name: 'Import' }));

    await waitFor(() => { expect(dialog.textContent).toContain('The import stopped after 1 of 3 changes: the store refused a change (STORE_UNAVAILABLE): away.'); });
    expect(dialog.textContent).toContain('Importing the file again with the ids kept completes it.');
  });

  it('shows a busy server\'s answer', async () => {
    const { dialogs } = show((url, init) => (url.startsWith('/api/layers/import/check') ? Response.json(PREVIEW)
      : init?.method === 'POST' ? Response.json({ problems: [{ path: '', problem: 'an import of yours is running' }], count: 1 }, { status: 429 }) : undefined));
    act(() => { dialogs.openImport('core.view'); });
    const dialog = await screen.findByRole('dialog', { name: 'Import layer' });
    choose();
    await within(dialog).findByText('Patrol');
    fireEvent.click(within(dialog).getByRole('button', { name: 'Import' }));

    await within(dialog).findByText('An import of yours is running.');
  });
});

describe('the server\'s texts', () => {
  it('become sentences', () => {
    expect(sentence('no layer')).toBe('No layer.');
    expect(sentence('Done!')).toBe('Done!');
    expect(sentence('')).toBe('');
  });
});
