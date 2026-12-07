/**
 * The plugin's state at the top of its Settings entry (M10, owner AJO A; PCA-fmv's "No encoder
 * installed"): the Monitor's chip and detail ({@link serverChip}), shown only while the server part
 * is not OK or is disabled. It asks `GET /api/plugins` every {@link POLL_MS} while it is shown and the
 * page is visible, as the Monitor does; a failed ask keeps the last state. It wears the Monitor's
 * classes, so it looks as there until the UXA gives it a look of its own.
 */
import { Chip } from '@emc2/plugin-sdk';
import { useEffect, useState } from 'react';
import { POLL_MS } from '../monitor/rates.ts';
import { serverChip } from '../plugin-status.ts';
import type { ServerStatus, SettingsApi } from './api.ts';

export function ServerStatusLine({ pluginId, api, initial }: {
  readonly pluginId: string;
  readonly api: Pick<SettingsApi, 'serverStatus'>;
  /** The state the shell read at its start, shown until the first answer. */
  readonly initial: ServerStatus | undefined;
}) {
  // `initial` is read once: the entry is keyed by plugin, and the poll brings any later state within POLL_MS.
  const [status, setStatus] = useState(initial);
  useEffect(() => {
    let live = true;
    let asking = false;
    const poll = async () => {
      if (asking || document.visibilityState === 'hidden') return;
      asking = true;
      try {
        const answer = await api.serverStatus(pluginId);
        if (live && answer.ok) setStatus(answer.value);
      } catch {
        // keeps the last state; the next tick asks again
      } finally {
        asking = false;
      }
    };
    void poll();
    const timer = setInterval(() => { void poll(); }, POLL_MS);
    const visible = () => { if (document.visibilityState === 'visible') void poll(); };
    document.addEventListener('visibilitychange', visible);
    return () => {
      live = false;
      clearInterval(timer);
      document.removeEventListener('visibilitychange', visible);
    };
  }, [api, pluginId]);

  if (status === undefined || (status.active && status.state === 'OK')) return null;
  const chip = serverChip(status.active, status.state, status.detail);
  return (
    <p className="plugin-status-line monitor-state" role="status">
      <span className="visually-hidden">Plugin state: </span>
      <Chip tone={chip.tone} label={chip.label} />
      {chip.detail !== '' && <span className="plugin-status-detail monitor-state-detail">{chip.detail}</span>}
    </p>
  );
}
