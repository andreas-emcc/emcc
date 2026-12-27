import { definePlugin } from '@emc2/plugin-sdk';
import { FmvPanel, VideoWindows } from './FmvPanel.tsx';
import { createStreamsStore, createVehicleLinksStore, createWindowsStore, hasLinks, type Switch } from './store.ts';
import { VideoView } from './VideoView.tsx';
import { WallView } from './Wall.tsx';
import { VIDEO_VIEW, WALL_VIEW } from './wall.ts';
import { createWmsSourceStore, WmsCacheSizeField, WmsFormatField, WmsLayerField } from './WmsFields.tsx';
import './fmv.css';

export default definePlugin({
  activate(ctx) {
    // The lists are read only while a link is configured (and something shows them): a server without links is never asked.
    let configured = hasLinks(ctx.settings);
    const linkSet: Switch = {
      get: () => configured,
      onChange: (listener) =>
        ctx.onSettingsChange((settings) => {
          configured = hasLinks(settings);
          listener(configured);
        }),
    };
    const streams = createStreamsStore(ctx.serverBase, linkSet);
    // M12's F3 (brief section 15, function 55): the video window and the wall, in the main page and in a window page alike.
    // Each window reads the list itself (V6: no channel messages).
    ctx.windows?.addView({ id: VIDEO_VIEW, title: 'FMV video', component: (p) => <VideoView {...p} ctx={ctx} streams={streams} /> });
    ctx.windows?.addView({ id: WALL_VIEW, title: 'FMV wall', component: (p) => <WallView {...p} ctx={ctx} streams={streams} /> });
    ctx.status.set('OK', 'ready');
    if (ctx.windows?.current != null) return; // a window page: the view is all it shows, and it starts no panel reading
    const windows = createWindowsStore();
    const vehicles = createVehicleLinksStore(ctx.serverBase, linkSet); // M12's F5, by the streams' rule (AXQ A)
    // A control panel in View (brief section 6); its icon is the manifest's.
    ctx.ui.addControlPanel({
      id: 'fmv',
      title: 'FMV',
      workspaces: ['core.view'],
      component: () => <FmvPanel ctx={ctx} streams={streams} vehicles={vehicles} windows={windows} />,
    });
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
  },
});
