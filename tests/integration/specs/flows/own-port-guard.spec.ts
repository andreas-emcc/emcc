// Quick run: @plugin-gmti @settings
// Quick run of this file alone: node tests/integration/run.mjs --skip-build -- specs/flows/own-port-guard.spec.ts
import { readFileSync } from 'node:fs';
import { expect, test } from '@playwright/test';
import { startFakeTiles } from '../../lib/fake-tiles.mjs';
import { stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import { installPlugins } from '../../lib/plugins.mjs';
import { pluginState, type Task } from '../../lib/udp-ports';

// ECore refuses a plugin listener on emcc's own port (cda/own-port-guard, owner AMK A; MCA, 2026-12-02). A gmti
// `tcp-server` link set to listen on the server's own HTTP port, 127.0.0.1:<port>:
//   - is refused: its connection task stays RESTARTING (it retries with its back-off), and the Monitor (GET /api/monitor,
//     what the Monitor workspace shows) gives the reason, one of the guard's two texts: the usual case, the web server
//     holds the port and the OS refuses the bind, "java.net.BindException: Address already in use: bind (emcc's own
//     port: N)" (on Linux without ": bind"); or, if the listener got the port, "port N is emcc's own port";
//   - the log has a warning naming the plugin, the task and the port; the server keeps answering on its port;
//   - the server starts again on the same port with the link still stored: it comes up healthy (a link's connection
//     task now waits until the web server holds its ports), and the link is refused again.
// The link is then set to another port and runs, so the refusal is the port's, not the link's; and started again with
// that link stored, its task runs within a few seconds of the server answering (the wait for the web server does not
// hold the links back).

test.describe.configure({ timeout: 300_000 });

const LINK = 'own-port';

async function setLink(server: OwnServer, port: number): Promise<void> {
  const url = `${server.baseUrl}/api/settings/plugins/gmti`;
  const { values } = await (await fetch(url)).json();
  const response = await fetch(url, {
    method: 'PUT', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ...values, links: [{ name: LINK, mode: 'tcp-server', direction: 'in', listen: { address: '127.0.0.1', port }, enabled: true }] }),
  });
  expect(response.status, `PUT gmti's settings: ${await response.text()}`).toBe(200);
}

async function task(server: OwnServer): Promise<Task | undefined> {
  return (await pluginState(server, 'gmti')).tasks.find((t) => t.name === LINK);
}

/** The guard's two reasons for `port` (owner AMK A; the CDA's wording). Java says "Address already in use: bind" on Windows, "Address already in use" on Linux (T7). */
function guardReason(port: number): RegExp {
  return new RegExp(`Address already in use(: bind)? \\(emcc's own port: ${port}\\)|port ${port} is emcc's own port`);
}

/** Waits until the link's task is RESTARTING with one of the guard's reasons; checks the log's warning; returns it. */
async function refused(server: OwnServer, port: number, step: string): Promise<Task> {
  const reason = guardReason(port);
  const isRefused = (t: Task | undefined) => t !== undefined && t.state === 'RESTARTING' && reason.test(t.reason ?? '');
  const ok = await expect.poll(async () => isRefused(await task(server)), { timeout: 20_000 }).toBe(true).then(() => true, () => false);
  const t = await task(server);
  const status = await pluginState(server, 'gmti');
  const description = `task ${JSON.stringify(t ?? null)}; status ${status.state}: ${status.detail}`;
  test.info().annotations.push({ type: step, description });
  console.log(`${step}: ${description}`);
  expect(ok, `${step}: the Monitor lists ${LINK} as RESTARTING with the guard's reason for ${port} (${description})`).toBe(true);
  const warnings = readFileSync(server.logFile, 'utf8').split(/\r?\n/)
    .filter((l) => /\bWARN\b/.test(l) && /Plugin gmti: connection task own-port (cannot bind|is refused)/.test(l) && reason.test(l));
  test.info().annotations.push({ type: `${step}: the log's warnings`, description: warnings.join(' | ') });
  expect(warnings.length, `${step}: a warning in the log naming gmti, ${LINK} and ${port}`).toBeGreaterThan(0);
  const health = await (await fetch(`${server.baseUrl}/api/health`)).json();
  expect(health.status, `${step}: the server still answers on its port`).toBe('UP');
  return t!;
}

test('a gmti tcp-server link on emcc\'s own port is refused (RESTARTING, the guard\'s reason in the Monitor, a warning in the log); the server starts again on that port with the link stored; on another port the link runs, and promptly after a start (owner AMK A)', async ({}, testInfo) => {
  const tiles = await startFakeTiles();
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      installPlugins(folders.pluginsDir, { tileTemplate: tiles.template });
      let server = await start();
      const port = server.port;
      await setLink(server, port);
      await refused(server, port, 'set to the own port');

      // Started again on the same port, the link stored: the server must come up.
      await stopOwnServer(server);
      server = await start([], { port });
      expect(server.port, 'the same port').toBe(port);
      await refused(server, port, 'after the restart');

      // Another port: the link runs.
      const other = await (async () => { const s = (await import('node:net')).createServer(); await new Promise<void>((r) => s.listen(0, '127.0.0.1', r)); const p = (s.address() as { port: number }).port; await new Promise((r) => s.close(r)); return p; })();
      await setLink(server, other);
      await expect.poll(async () => (await task(server))?.state, { message: 'on another port the link runs', timeout: 20_000 }).toBe('RUNNING');

      // Started again with that link stored: the task waits for the web server, then starts promptly.
      await stopOwnServer(server);
      server = await start([], { port });
      const up = Date.now();
      await expect.poll(async () => (await task(server))?.state, { message: 'the stored link runs promptly after the start', timeout: 10_000, intervals: [100, 250, 500] }).toBe('RUNNING');
      const ms = Date.now() - up;
      testInfo.annotations.push({ type: 'the link RUNNING after the server answered', description: `${ms} ms` });
      expect(ms, 'within 5 s of the server answering').toBeLessThan(5_000);
      expect(readFileSync(server.logFile, 'utf8'), 'the gate opened').toMatch(/The links' connection tasks start; no link may listen on emcc's own ports/);
      await stopOwnServer(server);
    });
  } finally {
    await tiles.close();
  }
});
