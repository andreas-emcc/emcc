// SDK 1.14.0 (CR-0068 part 3, owner AUM A; ADR-0074 point 10): the layer dialogs' calls, and the
// test kit's record of them.
import { describe, expect, it } from 'vitest';
import type { WorkspaceInfo } from '../src/index.ts';
import { createFakeContext } from '../src/testing/index.ts';

const SIMULATION: WorkspaceInfo = { id: 'simulator.simulation', name: 'Simulation', order: 10 };

describe('the layer dialogs (SDK 1.14.0)', () => {
  it('records each export with its layer, and sends nothing to the store', () => {
    const ctx = createFakeContext({ pluginId: 'layer-panel' });
    ctx.ui.openLayerExport?.('0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f01');
    ctx.ui.openLayerExport?.('0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f02');
    expect(ctx.layerExportsOpened).toEqual(['0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f01', '0193b6a0-1c2d-7e3f-8a40-5b6c7d8e9f02']);
    expect(ctx.submitted).toEqual([]);
  });

  it('records each import with the workspace shown, where the import goes', () => {
    const ctx = createFakeContext({ pluginId: 'layer-panel', workspaces: [SIMULATION] });
    ctx.ui.openLayerImport?.();
    ctx.switchWorkspace('simulator.simulation');
    ctx.ui.openLayerImport?.();
    expect(ctx.layerImportsOpened).toEqual([{ workspace: 'core.view' }, { workspace: 'simulator.simulation' }]);
    expect(ctx.submitted).toEqual([]);
  });
});
