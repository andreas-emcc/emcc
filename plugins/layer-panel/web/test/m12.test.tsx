// Acceptance criteria 36 to 42 of the brief (M12): "Export layer…" in a row's "More actions" menu
// and "Import layer…" in View's toolbar (functions 25 and 26; web SDK 1.14.0, CR-0068 part 3). The
// shell's dialogs are the CDA's; the fake context records `layerExportsOpened` and
// `layerImportsOpened`. Criterion 43 is a browser check with the shell's dialogs.
// @vitest-environment jsdom
import { act, cleanup, fireEvent, within } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import type { WorkspaceInfo } from '@emc2/plugin-sdk';
import { createFakeUser } from '@emc2/plugin-sdk/testing';
import { openBrowser, settle, type Browser } from './browser.tsx';
import { FakeServer, layer, layerIn } from './fakeServer.ts';

afterEach(cleanup);

const SIM: WorkspaceInfo = { id: 'simulator.simulation', name: 'Simulation', viewPermission: 'plugin.simulator.view', editPermission: 'plugin.simulator.edit', order: 10 };
const BOTH = ['layers.edit', 'objects.edit'];

function button(browser: Browser, name: string): HTMLButtonElement {
  return browser.view.getByRole<HTMLButtonElement>('button', { name });
}

/** Opens a row's menu and chooses "Export layer…". */
async function exportFrom(browser: Browser, name: string): Promise<void> {
  fireEvent.click(button(browser, `More actions for ${name}`));
  fireEvent.click(browser.view.getByRole('menuitem', { name: 'Export layer…' }));
  await settle();
}

describe('AC36 (M12): the menu', () => {
  it('each own row has "More actions for <name>" with "Export layer…", which opens the export of that layer and sends nothing', async () => {
    const server = new FakeServer([layer('A', 2), layer('B', 1)]);
    const one = await openBrowser(server);
    const more = button(one, 'More actions for B');
    // At the row's end, after the delete button.
    expect(within(one.row('B')).getAllByRole('button').map((b) => b.getAttribute('aria-label')).slice(-2)).toEqual(['Delete B', 'More actions for B']);
    expect([more.getAttribute('aria-haspopup'), more.getAttribute('aria-expanded')]).toEqual(['menu', 'false']);
    fireEvent.click(more);
    expect(more.getAttribute('aria-expanded')).toBe('true');
    expect(one.view.getByRole('menu').textContent).toBe('Export layer…');

    fireEvent.click(one.view.getByRole('menuitem', { name: 'Export layer…' }));
    await settle();
    expect(one.ctx.layerExportsOpened).toEqual([server.layerNamed('B').id]);
    expect(server.requests).toEqual([]);
    expect(one.view.queryByRole('menu')).toBeNull();
    // Choosing it does not make the row's layer active.
    expect(one.map.activeLayer.value).toBe(server.layerNamed('A').id);
  });

  it('reference rows have no menu', async () => {
    const server = new FakeServer([layer('V1', 1), layerIn(SIM.id, 'S1', 2)]);
    const one = await openBrowser(server, { workspaces: [SIM], workspace: SIM.id });
    expect(one.referenced()).toEqual(['V1']);
    expect(one.view.queryByRole('button', { name: 'More actions for V1' })).toBeNull();
    await exportFrom(one, 'S1');
    expect(one.ctx.layerExportsOpened).toEqual([server.layerNamed('S1').id]);
  });
});

describe('AC37 (M12): export for everyone who sees it', () => {
  it('works without layers.edit and on a locked layer', async () => {
    const server = new FakeServer([{ ...layer('A', 2), locked: true }, layer('B', 1)]);
    const one = await openBrowser(server, { user: createFakeUser({ permissions: [] }) });
    expect(button(one, 'More actions for A').disabled).toBe(false);
    await exportFrom(one, 'A');
    await exportFrom(one, 'B');
    expect(one.ctx.layerExportsOpened).toEqual([server.layerNamed('A').id, server.layerNamed('B').id]);
    expect(server.requests).toEqual([]);
  });
});

describe('AC38 (M12): the import button', () => {
  it('in View sits after "New layer" and opens the import into View, sending nothing', async () => {
    const server = new FakeServer([layer('A', 1)]);
    const one = await openBrowser(server);
    const toolbar = button(one, 'New layer').parentElement;
    expect(toolbar === null ? [] : within(toolbar).getAllByRole('button').map((b) => b.textContent)).toEqual(['New layer', 'Import layer…']);
    fireEvent.click(button(one, 'Import layer…'));
    await settle();
    expect(one.ctx.layerImportsOpened).toEqual([{ workspace: 'core.view' }]);
    expect(server.requests).toEqual([]);
  });

  it('sits after "Create first layer" with no layers', async () => {
    const one = await openBrowser(new FakeServer([]));
    const toolbar = button(one, 'Create first layer').parentElement;
    expect(toolbar === null ? [] : within(toolbar).getAllByRole('button').map((b) => b.textContent)).toEqual(['Create first layer', 'Import layer…']);
    fireEvent.click(button(one, 'Import layer…'));
    expect(one.ctx.layerImportsOpened).toHaveLength(1);
  });
});

describe('AC39 (M12): its rights', () => {
  for (const permissions of [['layers.edit'], ['objects.edit'], []]) {
    it(`with [${permissions.join(', ')}] it is disabled with "You may not import layers" and opens nothing`, async () => {
      const one = await openBrowser(new FakeServer([layer('A', 1)]), { user: createFakeUser({ permissions }) });
      const importButton = button(one, 'Import layer…');
      expect([importButton.disabled, importButton.title]).toEqual([true, 'You may not import layers']);
      fireEvent.click(importButton);
      expect(one.ctx.layerImportsOpened).toEqual([]);
    });
  }

  it('with layers.edit and objects.edit it works', async () => {
    const one = await openBrowser(new FakeServer([layer('A', 1)]), { user: createFakeUser({ permissions: BOTH }) });
    expect(button(one, 'Import layer…').disabled).toBe(false);
    fireEvent.click(button(one, 'Import layer…'));
    expect(one.ctx.layerImportsOpened).toHaveLength(1);
  });
});

describe('AC40 (M12): not in Simulation', () => {
  it('is not shown after a switch to Simulation, and is again back in View', async () => {
    const server = new FakeServer([layer('V1', 1), layerIn(SIM.id, 'S1', 2)]);
    const one = await openBrowser(server, { workspaces: [SIM] });
    const switchTo = (id: string) => {
      act(() => {
        one.map.switchWorkspace();
        one.ctx.switchWorkspace(id);
        server.sendSnapshot(one.ctx);
      });
    };
    expect(one.view.queryByRole('button', { name: 'Import layer…' })).not.toBeNull();
    switchTo(SIM.id);
    expect(one.listed()).toEqual(['S1']);
    expect(one.view.queryByRole('button', { name: 'Import layer…' })).toBeNull();
    switchTo('core.view');
    expect(one.view.queryByRole('button', { name: 'Import layer…' })).not.toBeNull();
  });
});

describe('AC41 (M12): after an import', () => {
  it("a layer created by another user's change events appears with its count, and the active layer stays", async () => {
    const server = new FakeServer([layer('A', 2), layer('B', 1)]);
    const one = await openBrowser(server);
    act(() => {
      one.map.activeLayer.set(server.layerNamed('B').id);
    });
    fireEvent.click(button(one, 'Import layer…'));
    act(() => {
      const imported = server.addLayerAs('core-shell', 'Imported', 3);
      server.addObject(imported.id);
      server.addObject(imported.id);
    });
    await settle();
    expect(one.listed()).toEqual(['Imported', 'A', 'B']);
    expect(one.row('Imported').textContent).toContain('2 objects');
    expect(one.map.activeLayer.value).toBe(server.layerNamed('B').id);
  });
});

describe('AC42 (M12): keys', () => {
  it('the menu button is a button in the row, the menu takes the focus, and Escape closes it and gives the focus back', async () => {
    const one = await openBrowser(new FakeServer([layer('A', 1)]));
    const more = button(one, 'More actions for A');
    // A native button: reached with Tab, Enter and Space press it.
    expect([more.tagName, more.tabIndex]).toEqual(['BUTTON', 0]);
    more.focus();
    fireEvent.click(more);
    const item = one.view.getByRole('menuitem', { name: 'Export layer…' });
    expect(document.activeElement).toBe(item);
    fireEvent.keyDown(item, { key: 'Escape' });
    expect(one.view.queryByRole('menu')).toBeNull();
    expect(document.activeElement).toBe(more);
    expect(one.ctx.layerExportsOpened).toEqual([]);
  });

  it("the item is the SDK's Menu item, a native button that Enter and Space choose; pressing it closes the menu", async () => {
    const server = new FakeServer([layer('A', 1)]);
    const one = await openBrowser(server);
    fireEvent.click(button(one, 'More actions for A'));
    const item = one.view.getByRole('menuitem', { name: 'Export layer…' });
    expect([item.tagName, item.closest('[role="menu"]')?.getAttribute('aria-label')]).toEqual(['BUTTON', 'Actions for A']);
    fireEvent.click(item);
    expect(one.ctx.layerExportsOpened).toEqual([server.layerNamed('A').id]);
    expect(document.activeElement).toBe(button(one, 'More actions for A'));
  });
});

describe('without the shell\'s dialogs (optional until the 1.14.0 freeze)', () => {
  it('shows neither the menu nor the import button', async () => {
    const one = await openBrowser(new FakeServer([layer('A', 1)]), {
      beforeActivate: (ctx) => {
        Object.assign(ctx.ui, { openLayerExport: undefined, openLayerImport: undefined });
      },
    });
    expect(one.view.queryByRole('button', { name: 'More actions for A' })).toBeNull();
    expect(one.view.queryByRole('button', { name: 'Import layer…' })).toBeNull();
  });
});
