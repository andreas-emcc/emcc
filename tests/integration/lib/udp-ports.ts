// Who holds a UDP port, for the port-change specs (MCA, 2026-12-01): the system's own table of UDP endpoints with the
// owning process (Windows: netstat -ano -p UDP; Linux: ss -uanp), and whether a fresh socket can bind the port now.
// Plus a snapshot of a plugin's state as Settings and the Monitor show it: its status line and its connection tasks.
import { spawnSync } from 'node:child_process';
import { createSocket } from 'node:dgram';
import type { OwnServer } from './own-server';

export type Holder = { address: string; port: number; pid: number };

/** Every UDP endpoint on `port` with its owning process, from the system's table. */
export function udpHolders(port: number): Holder[] {
  if (process.platform === 'win32') {
    const out = spawnSync('netstat', ['-ano', '-p', 'UDP'], { encoding: 'utf8' }).stdout ?? '';
    const holders: Holder[] = [];
    for (const line of out.split(/\r?\n/)) {
      const m = /^\s*UDP\s+(\S+):(\d+)\s+\S+\s+(\d+)\s*$/.exec(line);
      if (m && Number(m[2]) === port) holders.push({ address: m[1], port, pid: Number(m[3]) });
    }
    return holders;
  }
  const out = spawnSync('ss', ['-uanpH'], { encoding: 'utf8' }).stdout ?? '';
  const holders: Holder[] = [];
  for (const line of out.split('\n')) {
    const m = /\s(\S+):(\d+)\s+\S+\s.*pid=(\d+)/.exec(line);
    // Java's UDP sockets are dual-stack on Linux: one bound to 127.0.0.1 is listed as [::ffff:127.0.0.1] (T7, 2026-12-21).
    if (m && Number(m[2]) === port) holders.push({ address: m[1].replace(/^\[::ffff:([\d.]+)\]$/, '$1'), port, pid: Number(m[3]) });
  }
  return holders;
}

/** Whether a new socket can bind `address:port` now; null when it can, else the error's code. */
export function bindError(port: number, address = '127.0.0.1'): Promise<string | null> {
  return new Promise((resolve) => {
    const socket = createSocket({ type: 'udp4', reuseAddr: false });
    socket.once('error', (error: NodeJS.ErrnoException) => {
      socket.close();
      resolve(error.code ?? error.message);
    });
    socket.bind({ port, address, exclusive: true }, () => socket.close(() => resolve(null)));
  });
}

/** What holds the port: emcc's own endpoints on it, any other process's, and whether it can be bound. */
export async function portState(server: OwnServer, port: number): Promise<{ port: number; emcc: string[]; others: Holder[]; bindable: boolean; bindError: string | null }> {
  const holders = udpHolders(port);
  const error = await bindError(port);
  return {
    port,
    emcc: holders.filter((h) => h.pid === server.pid).map((h) => `${h.address}:${h.port}`),
    others: holders.filter((h) => h.pid !== server.pid),
    bindable: error === null,
    bindError: error,
  };
}

export type Task = { name: string; state: string; peer: string | null; counters: Record<string, number>; details: Record<string, string>; reason: string | null };

/** The plugin's status line (as Settings and the status popover show it) and its connection tasks (the Monitor's). */
export async function pluginState(server: OwnServer, plugin: string): Promise<{ state: string; detail: string; tasks: Task[] }> {
  const plugins = (await (await fetch(`${server.baseUrl}/api/plugins`)).json()) as Array<{ id: string; status: { state: string; detail: string } }>;
  const status = plugins.find((p) => p.id === plugin)?.status ?? { state: 'missing', detail: '' };
  const monitor = await (await fetch(`${server.baseUrl}/api/monitor`)).json();
  const tasks = ((monitor.plugins as Array<{ id: string; tasks: Task[] }>).find((p) => p.id === plugin)?.tasks ?? []);
  return { state: status.state, detail: status.detail, tasks };
}

/** A UDP port free on 127.0.0.1 now, outside `avoid` (the ESA's and a running emcc's ports). */
export async function freePort(avoid: number[] = []): Promise<number> {
  for (;;) {
    const socket = createSocket('udp4');
    await new Promise<void>((resolve) => socket.bind(0, '127.0.0.1', () => resolve()));
    const { port } = socket.address();
    await new Promise<void>((resolve) => socket.close(() => resolve()));
    if (!avoid.includes(port) && udpHolders(port).length === 0) return port;
  }
}
