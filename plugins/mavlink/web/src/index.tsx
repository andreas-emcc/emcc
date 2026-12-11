// The entry module ("web.entry" in plugin.json, built to dist/index.js). The shell imports it and
// calls activate(ctx) once, with a 10 s timeout. The Vehicles panel appears in Simulation only (the
// brief, function 25), for users with plugin.mavlink.view, and with it the mission overlay (function 26).
import { Plane } from 'lucide-react';
import { definePlugin, MAP_VIEW } from '@emc2/plugin-sdk';
import type { MapView } from '@emc2/plugin-sdk';
import { VEHICLES_TITLE, VehiclesPanel } from './VehiclesPanel.tsx';
import { VehiclesServer } from './vehicles.ts';
import { MissionsModel } from './missions.ts';
import './mavlink.css';

export const SIMULATION = 'simulator.simulation';
export const VIEW = 'plugin.mavlink.view';
export const CONTROL = 'plugin.mavlink.control';

export default definePlugin({
  activate(ctx) {
    // Without view the server refuses every read, so nothing is added (the brief, section 5).
    if (!ctx.user.has(VIEW)) {
      ctx.status.set('OK', `no ${VIEW}: nothing to show`);
      return;
    }
    const server = new VehiclesServer(ctx.serverBase);
    const missions = new MissionsModel(server, ctx.workspace, ctx.setup);
    let map: MapView | null = null;
    const selection = () => map?.selection ?? null;
    ctx.ui.addPanel({
      id: 'vehicles',
      title: VEHICLES_TITLE,
      icon: Plane,
      defaultPane: 'right',
      order: 140,
      workspaces: [SIMULATION],
      component: () => (
        <VehiclesPanel
          server={server}
          control={ctx.user.has(CONTROL)}
          selection={selection}
          notify={(message) => {
            ctx.notify({ severity: 'warning', message });
          }}
          missions={missions}
        />
      ),
    });
    ctx.status.set('OK', 'ready');
    // A click on a row selects the vehicle on the map, and the missions are drawn on it; without a map view neither.
    ctx.services.get(MAP_VIEW).then(
      (m) => {
        map = m;
        missions.setMap(m);
      },
      (e: unknown) => {
        ctx.log.info('no map view: a row selects nothing', e);
      },
    );
  },
});
