// The Vehicles panel (the brief, function 25): one row per vehicle, grouped by link, with Hand over
// and Take back for users with plugin.mavlink.control. It reads GET vehicles once a second while it
// is shown (mounted), hands the rows to the mission overlay (function 26), and a click on a row
// selects the vehicle on the map.
import { useEffect, useState } from 'react';
import { Button, Checkbox, List, ListRow, Notice, PanelFrame } from '@emc2/plugin-sdk';
import type { MissionsModel } from './missions.ts';
import { useMissions } from './missions.ts';
import type { LinkRow, VehicleRow, VehiclesServer } from './vehicles.ts';
import { linksOf } from './vehicles.ts';

export const VEHICLES_TITLE = 'Vehicles';
/** How often the panel reads GET vehicles. */
export const READ_EVERY_MS = 1_000;

/** The map's selection, when there is a map view. */
export interface Selection {
  readonly value: readonly string[];
  set(ids: readonly string[]): void;
  onChange(listener: (ids: readonly string[]) => void): () => void;
}

export interface VehiclesPanelProps {
  readonly server: VehiclesServer;
  /** The user may hand vehicles over and take them back (plugin.mavlink.control). */
  readonly control: boolean;
  readonly selection: () => Selection | null;
  readonly notify: (message: string) => void;
  readonly missions: MissionsModel;
}

/** The mission's place, `3 / 12` (the current item numbered from 1, as QGroundControl numbers them), or a dash without one. */
/** The " · " between the parts of a line, as the Cameras panel has it, so the parts do not read as one phrase (the UXA's U1). */
function Dot() {
  return <span className="mavlink-muted">·</span>;
}

export function missionText(mission: VehicleRow['mission']): string {
  if (mission.count === 0) return '–';
  return `${String((mission.current ?? 0) + 1)} / ${String(mission.count)}`;
}

export function VehiclesPanel(props: VehiclesPanelProps) {
  const { server, control, selection, notify, missions } = props;
  const missionsShown = useMissions(missions).show;
  const [links, setLinks] = useState<readonly LinkRow[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [selected, setSelected] = useState<readonly string[]>(() => selection()?.value ?? []);
  const [busy, setBusy] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    let reading = false;
    const read = async (): Promise<void> => {
      if (reading) return;
      reading = true;
      const answer = await server.get('vehicles');
      reading = false;
      if (!alive) return;
      if (answer.ok) {
        const rows = linksOf(answer.body);
        setLinks(rows);
        missions.update(rows);
        setError(null);
      } else {
        setError(answer.message);
      }
    };
    void read();
    const timer = setInterval(() => void read(), READ_EVERY_MS);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, [server, missions]);

  useEffect(() => {
    const s = selection();
    if (s === null) return undefined;
    return s.onChange(setSelected);
  }, [selection]);

  const handOver = async (v: VehicleRow, give: boolean): Promise<void> => {
    setBusy(v.id);
    const answer = await server.post(`vehicles/${encodeURIComponent(v.id)}/${give ? 'hand-over' : 'take-back'}`);
    setBusy(null);
    if (answer.ok) {
      setLinks((now) => now?.map((l) => ({ ...l, vehicles: l.vehicles.map((x) => (x.id === v.id ? { ...x, handedOver: give } : x)) })) ?? now);
    } else {
      notify(`${v.name}: ${answer.message}`);
    }
  };

  return (
    <PanelFrame title={VEHICLES_TITLE} heading={false}>
      {error === null ? null : <Notice severity="error">{error}</Notice>}
      {control ? null : <Notice>You can see the vehicles. Handing them over and taking them back needs the MAVLink control permission.</Notice>}
      <Checkbox
        label="Show missions on the map"
        checked={missionsShown}
        onChange={(on) => {
          missions.setShow(on);
        }}
      />
      {links === null ? (
        <p className="mavlink-muted">Reading the vehicles…</p>
      ) : links.length === 0 ? (
        <p className="mavlink-muted">No MAVLink links. An administrator adds them in Settings › MAVLink.</p>
      ) : (
        links.map((link) => (
          <section key={link.id} className="mavlink-link" aria-label={`Link ${link.name}`}>
            <header className="mavlink-link-head">
              <span className="mavlink-link-name">{link.name}</span>
              <Dot />
              <span className={link.degraded ? 'mavlink-warning' : 'mavlink-muted'}>{link.state}</span>
              <Dot />
              <span className="mavlink-muted">{link.signed ? 'Signed' : 'Unsigned'}</span>
            </header>
            {link.vehicles.length === 0 ? (
              <p className="mavlink-muted">No vehicles while the link is not running.</p>
            ) : (
              <List label={`Vehicles of ${link.name}`}>
                {link.vehicles.map((v) => (
                  <ListRow
                    key={v.id}
                    selected={selected.includes(v.object)}
                    onSelect={() => {
                      selection()?.set([v.object]);
                    }}
                  >
                    <div className="mavlink-vehicle">
                      <div className="mavlink-vehicle-line">
                        <span className="mavlink-vehicle-name">{v.name}</span>
                        <span className="mavlink-muted">
                          {v.kind === 'fixed-wing' ? 'Fixed-wing' : 'Multirotor'}, system {v.systemId}
                        </span>
                      </div>
                      <div className="mavlink-vehicle-line">
                        <span>{v.handedOver ? 'Handed over' : 'Not handed over'}</span>
                        <Dot />
                        <span>{v.armed ? 'Armed' : 'Disarmed'}</span>
                        <Dot />
                        <span>{v.mode}</span>
                      </div>
                      <div className="mavlink-vehicle-line">
                        <span>{v.onGround ? 'On the ground' : `${v.altitude.toFixed(0)} m above home`}</span>
                        <Dot />
                        <span>{v.speed.toFixed(1)} m/s</span>
                        <Dot />
                        <span>Mission {missionText(v.mission)}</span>
                      </div>
                      <div className="mavlink-vehicle-actions">
                        {v.handedOver ? (
                          <Button
                            disabled={!control || busy === v.id}
                            {...(control ? {} : { title: 'Taking a vehicle back needs the MAVLink control permission' })}
                            label={`Take back ${v.name}`}
                            onClick={() => void handOver(v, false)}
                          >
                            Take back
                          </Button>
                        ) : (
                          <Button
                            variant="primary"
                            disabled={!control || busy === v.id}
                            {...(control ? {} : { title: 'Handing a vehicle over needs the MAVLink control permission' })}
                            label={`Hand over ${v.name}`}
                            onClick={() => void handOver(v, true)}
                          >
                            Hand over
                          </Button>
                        )}
                      </div>
                    </div>
                  </ListRow>
                ))}
              </List>
            )}
          </section>
        ))
      )}
    </PanelFrame>
  );
}
