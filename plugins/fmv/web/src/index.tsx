import { definePlugin } from '@emc2/plugin-sdk';
import { FmvPanel, VideoWindows } from './FmvPanel.tsx';
import { createStreamsStore, createWindowsStore, hasLinks } from './store.ts';
import { createWmsSourceStore, WmsCacheSizeField, WmsFormatField, WmsLayerField } from './WmsFields.tsx';
import './fmv.css';

export default definePlugin({
  activate(ctx) {
    // The list is read only while a link is configured (and something shows it): a server without links is never asked.
    let configured = hasLinks(ctx.settings);
    const streams = createStreamsStore(ctx.serverBase, {
      get: () => configured,
      onChange: (listener) =>
        ctx.onSettingsChange((settings) => {
          configured = hasLinks(settings);
          listener(configured);
        }),
    });
    const windows = createWindowsStore();
    // A control panel in View (brief section 6); its icon is the manifest's.
    ctx.ui.addControlPanel({ id: 'fmv', title: 'FMV', workspaces: ['core.view'], component: () => <FmvPanel ctx={ctx} streams={streams} windows={windows} /> });
    // The windows stay open while the user works elsewhere, also when the panel's pane is closed: they sit in the map pane.
    ctx.ui.addMapPaneOverlay({
      id: 'fmv-windows',
      position: 'bottom-left',
      workspaces: ['*'],
      component: () => <VideoWindows ctx={ctx} streams={streams} windows={windows} />,
    });
    // The WMS source's drawn fields in Settings (M10 F9; SDK 1.10.0): one source state for the layer and the format
    const wmsSource = createWmsSourceStore(ctx.serverBase);
    ctx.ui.addSettingsField({ name: 'wms-layer', component: (p) => <WmsLayerField {...p} store={wmsSource} /> });
    ctx.ui.addSettingsField({ name: 'wms-format', component: (p) => <WmsFormatField {...p} store={wmsSource} /> });
    ctx.ui.addSettingsField({ name: 'wms-cache-size', component: (p) => <WmsCacheSizeField {...p} /> }); // M11 function 48
    ctx.status.set('OK', 'ready');
  },
});

