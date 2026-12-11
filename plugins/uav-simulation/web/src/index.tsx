// The entry module ("web.entry" in plugin.json, built to dist/index.js). The shell imports it and
// calls activate(ctx) once, with a 10 s timeout. Everything it adds appears in Simulation only
// (brief function 11): the Cameras panel, with its own "New camera" (function 15), and the object
// action "New camera" (function 12). From M10's V4 the cameras' fields of view on the Simulation map
// (function 18). From M11's V2 the service uav-simulation.scenario (function 31).
import { Video } from 'lucide-react';
import { definePlugin, MAP_VIEW } from '@emc2/plugin-sdk';
import { CamerasModel } from './cameras.ts';
import { CAMERAS_TITLE, CamerasPanel } from './CamerasPanel.tsx';
import { FieldOfViewModel } from './fieldOfView.ts';
import type { Rights } from './CamerasPanel.tsx';
import { SCENARIO, scenarioService } from './scenario.ts';
import { CamerasServer } from './server.ts';
import './uav-simulation.css';

export const SIMULATION = 'simulator.simulation';
export const VIEW = 'plugin.uav-simulation.view';
export const EDIT = 'plugin.uav-simulation.edit';
export const RUN = 'plugin.uav-simulation.run';

const WORKSPACES = [SIMULATION];

export default definePlugin({
  activate(ctx) {
    const server = new CamerasServer(ctx.serverBase);
    // Function 31: the scenario's service, for every user: the server answers each call by its permission
    // (edit), and the simulator names a refusal. The panel, when there is one, reads the cameras again.
    let imported = (): void => undefined;
    ctx.services.provide(SCENARIO, scenarioService(server, () => { imported(); }));
    // Without view the server refuses every read, so nothing else is added (brief section 6).
    if (!ctx.user.has(VIEW)) {
      ctx.status.set('OK', `no ${VIEW}: nothing to show`);
      return;
    }
    const rights: Rights = { edit: ctx.user.has(EDIT), run: ctx.user.has(RUN) };
    // Function 15: the panel's "New camera" looks the one selected object up by id, and knows Simulation's
    // layers from a subscription without objects (only layers and their counts come).
    const model = new CamerasModel(server, (id) => ctx.objects.get([id]).then((r) => r.found[0] ?? null));
    imported = () => void model.read();
    // Function 18: drawn on the map view once it is there; the switch is kept in the setup share.
    const fieldOfView = new FieldOfViewModel(server, model, ctx.workspace, ctx.setup);
    ctx.livePicture.subscribe(
      {
        snapshot: (snapshot) => {
          model.layersSnapshot(snapshot.layers);
        },
        changes: (batch) => {
          model.layerChanges(batch);
        },
      },
      { objects: false, workspaces: WORKSPACES },
    );
    const panel = ctx.ui.addPanel({
      id: 'cameras',
      title: CAMERAS_TITLE,
      icon: Video,
      defaultPane: 'right',
      order: 130,
      workspaces: WORKSPACES,
      component: () => <CamerasPanel model={model} rights={rights} fieldOfView={fieldOfView} />,
    });
    // Function 12: on one core.symbol, in Simulation, for users with edit. The server refuses an
    // object that is not in a Simulation layer, and opens the camera a track already has (U2).
    ctx.actions.addObjectAction({
      id: 'new-camera',
      label: 'New camera',
      icon: Video,
      group: 'simulator',
      order: 40,
      appliesTo: { types: ['core.symbol'] },
      multiple: false,
      permission: EDIT,
      workspaces: WORKSPACES,
      run: ([id]) => {
        if (id === undefined) return;
        panel.show();
        void model.newCamera(id).then((ok) => {
          if (!ok) ctx.notify({ severity: 'warning', message: model.getState().failure?.message ?? 'No camera was made' });
        });
      },
    });
    ctx.status.set('OK', 'ready');
    // "Use selection" and the panel's "New camera" follow the map's selection, and "Select on map" picks
    // on it; without a map view they stay off, and "Select on map" is not shown (function 16).
    ctx.services.get(MAP_VIEW).then(
      (map) => {
        model.setMap(map);
        fieldOfView.setMap(map);
      },
      (e: unknown) => {
        ctx.log.info('no map view: "Use selection", "New camera" in the panel, "Select on map" and the fields of view stay off', e);
      },
    );
  },
});
