// Quick run: @release
// Quick run of this file alone, on the Linux test host (as a user with passwordless sudo), with the Linux release zip:
//   export EMC2_RELEASE_ZIP=<the linux-x64 release zip> EMC2_LINUX_SERVICE=1
//   node tests/integration/run.mjs --skip-build -- specs/release/linux-service.spec.ts
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { createLayer, LiveClient } from '../../lib/live.mjs';
import { freePort, isUp } from '../../lib/release';

// M12 T7 (point 13, ADR-0063 point 7): the Linux release's systemd service, run as the release's readme says.
// - The zip, unpacked with `unzip` as root into a folder under /opt, keeps its Unix modes: the scripts, the runtime's
//   programs and ffmpeg are executable without a chmod; the texts are not.
// - service/service-install.sh refuses without root, and without a login setting.
// - Installed (no login, this computer only, a port of the test's own): the install makes the system account `emcc`
//   (a system uid, its own group, no home, no login shell) when there is none; the unit `emcc` is enabled and active,
//   runs as that account with restart on failure after 10 s, SIGTERM, 60 s to stop, umask 0077 and systemd's hardening;
//   the folder is root's and read-only to the account, which writes only data/, logs/ and settings/credentials/
//   (0750, 0750, 0700, files 0600), with SELinux's labels when SELinux is on. A second install is refused.
// - A stop is the orderly shutdown (Spring's graceful shutdown, then "ECore stopped" last; no ERROR line), well within
//   60 s, and systemd counts it a success. The picture is kept across it.
// - A killed process is started again by systemd after about 10 s; `systemctl restart` restarts it.
// - service-uninstall.sh stops and removes the unit and keeps data/, logs/ and settings/; a second uninstall says
//   there is none. The account stays, as the script says.
// - A port below 1024 gets CAP_NET_BIND_SERVICE and nothing more, and the service listens there.
// The account's rights are checked as the account (sudo -u emcc). When the test made the account, it removes it at the
// end, so the next run makes it again (on the test host since 2026-12-21: the agents' login user is agents; MCA).
// Skipped, with the reason: not on Linux, without EMC2_RELEASE_ZIP, without EMC2_LINUX_SERVICE=1 (it installs a
// system unit), without passwordless sudo, or when a unit `emcc` is installed already (it is never touched).
// The folder /opt/ita-svc-<hex> is the test's own and is removed at the end. About 2 to 3 minutes.

const ZIP = process.env.EMC2_RELEASE_ZIP ?? '';

function run(command: string, args: string[], cwd?: string): { status: number; out: string } {
  const r = spawnSync(command, args, { cwd, encoding: 'utf8', timeout: 120_000 });
  return { status: r.status ?? -1, out: `${r.stdout ?? ''}${r.stderr ?? ''}` };
}
const sudo = (args: string[], cwd?: string) => run('sudo', ['-n', ...args], cwd);
const unitExists = () => run('systemctl', ['cat', 'emcc.service']).status === 0 || existsSync('/etc/systemd/system/emcc.service');

function skipReason(): string | undefined {
  if (process.platform !== 'linux') return 'the systemd service is Linux only';
  if (!ZIP) return 'no EMC2_RELEASE_ZIP (the Linux release zip)';
  if (process.env.EMC2_LINUX_SERVICE !== '1') return 'EMC2_LINUX_SERVICE=1 not set (the spec installs a system unit, on a test host only)';
  if (sudo(['true']).status !== 0) return 'no passwordless sudo';
  if (unitExists()) return 'a unit emcc is installed already; the spec does not touch it';
  return undefined;
}
const SKIP = skipReason();
test.skip(SKIP !== undefined, SKIP ?? '');
test.describe.configure({ timeout: 420_000 });

/** The unit's properties, as systemctl show gives them. */
function show(...names: string[]): Record<string, string> {
  const { out } = run('systemctl', ['show', 'emcc.service', '-p', names.join(',')]);
  return Object.fromEntries(out.trim().split('\n').filter(Boolean).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]));
}

/** Mode and owner through sudo: data/, logs/ and settings/credentials/ are closed to others. */
const mode = (path: string) => parseInt(sudo(['stat', '-c', '%a', path]).out.trim(), 8);
const ownerName = (path: string) => sudo(['stat', '-c', '%U', path]).out.trim();
/** Whether the account emcc may write `path`. */
const writableByAccount = (path: string) => sudo(['-u', 'emcc', 'test', '-w', path]).status === 0;
const account = () => run('getent', ['passwd', 'emcc']).out.trim();

async function upWithin(base: string, ms: number): Promise<number> {
  const start = Date.now();
  await expect.poll(() => isUp(base), { message: `${base} up`, timeout: ms, intervals: [500] }).toBe(true);
  return Date.now() - start;
}

test('the Linux service: installed, run as emcc with its folder rights, stopped in order, restarted after a kill, uninstalled; a low port gets only CAP_NET_BIND_SERVICE (M12 T7, ADR-0063 point 7)', async () => {
  const folder = `/opt/ita-svc-${Math.random().toString(16).slice(2, 14).padEnd(12, '0')}`;
  let emcc = '';
  const note = (what: string) => console.log(`[linux-service] ${what}`);
  /** Appends settings lines to the root-owned settings/emcc.properties, as an admin would. */
  const setting = (lines: string[]) => {
    const r = spawnSync('sudo', ['-n', 'tee', '-a', join(emcc, 'settings', 'emcc.properties')], { input: `\n${lines.join('\n')}\n`, encoding: 'utf8' });
    expect(r.status, 'settings written').toBe(0);
  };
  const script = (name: string, asRoot = true) => (asRoot ? sudo([`./service/${name}`], emcc) : run(`./service/${name}`, [], emcc));
  const logFile = () => join(emcc, 'logs', 'emcc.log');
  const log = () => {
    const r = sudo(['cat', logFile()]);
    return r.status === 0 ? r.out : '';
  };
  const accountBefore = account();
  let madeAccount = false;

  try {
    await test.step('unpacked as root with unzip: the Unix modes are kept', async () => {
      expect(sudo(['mkdir', folder]).status).toBe(0);
      const unzip = sudo(['unzip', '-q', ZIP, '-d', folder]);
      expect(unzip.status, unzip.out).toBe(0);
      const tops = run('ls', [folder]).out.trim().split('\n');
      expect(tops, 'the zip unpacks to one folder').toHaveLength(1);
      emcc = join(folder, tops[0]);
      expect(ownerName(emcc), 'unpacked by root').toBe('root');
      const executables = ['start.sh', 'upgrade.sh', 'install-openh264.sh', 'service/service-install.sh', 'service/service-uninstall.sh', 'runtime/bin/java', 'runtime/lib/jspawnhelper', 'tools/ffmpeg/ffmpeg'];
      for (const f of executables) expect(mode(join(emcc, f)) & 0o111, `${f} executable for all`).toBe(0o111);
      for (const f of ['README.txt', 'LICENSE', 'app/emc2-app.jar', 'settings/emcc.properties']) expect(mode(join(emcc, f)) & 0o111, `${f} not executable`).toBe(0);
    });

    await test.step('the install refuses without root, and without a login setting', async () => {
      const notRoot = script('service-install.sh', false);
      expect(notRoot.status).toBe(1);
      expect(notRoot.out).toContain('Run this as root');
      const noLogin = script('service-install.sh');
      expect(noLogin.status, noLogin.out).toBe(1);
      expect(noLogin.out).toContain('sets no login');
      expect(unitExists(), 'no unit after a refusal').toBe(false);
    });

    const port = await freePort();
    const base = `http://127.0.0.1:${port}`;
    setting(['# ITA T7: no login, this computer only, a port of the test\'s own', 'emc2.login.mode=none', 'server.address=127.0.0.1', `server.port=${port}`]);

    await test.step('installed: the unit, the account and the folder rights', async () => {
      const install = script('service-install.sh');
      note(`install: ${install.out.trim().replace(/\n/g, ' | ')}`);
      expect(install.status, install.out).toBe(0);
      expect(install.out).toContain('The service emcc is installed and starting');
      if (accountBefore === '') {
        expect(install.out, 'the install makes the account').toContain('Making the system account emcc');
        madeAccount = true;
        const [, , uid, , , home, shell] = account().split(':');
        note(`the account: ${account()}`);
        expect(Number(uid), 'a system uid').toBeLessThan(1000);
        expect(home).toBe('/nonexistent');
        expect(shell).toBe('/sbin/nologin');
        expect(run('id', ['-gn', 'emcc']).out.trim(), 'its own group').toBe('emcc');
        expect(existsSync('/nonexistent'), 'no home made').toBe(false);
      } else note(`the account emcc was there before the install (${accountBefore}): its making not tested`);
      note(`up in ${await upWithin(base, 90_000)} ms`);
      await expect.poll(log, { message: 'logs/emcc.log says ready', timeout: 10_000 }).toMatch(/emcc ready at/);

      const p = show('ActiveState', 'UnitFileState', 'User', 'Restart', 'RestartUSec', 'KillSignal', 'TimeoutStopUSec', 'UMask', 'NoNewPrivileges', 'ProtectSystem', 'ProtectHome', 'PrivateTmp', 'CapabilityBoundingSet', 'AmbientCapabilities', 'MainPID', 'WorkingDirectory');
      note(`unit: ${JSON.stringify(p)}`);
      expect(p).toMatchObject({ ActiveState: 'active', UnitFileState: 'enabled', User: 'emcc', Restart: 'on-failure', RestartUSec: '10s', KillSignal: '15', TimeoutStopUSec: '1min', UMask: '0077', NoNewPrivileges: 'yes', ProtectSystem: 'strict', ProtectHome: 'read-only', PrivateTmp: 'yes', CapabilityBoundingSet: '', AmbientCapabilities: '', WorkingDirectory: emcc });
      expect(run('ps', ['-o', 'user=', '-p', p.MainPID]).out.trim(), 'the server runs as emcc').toBe('emcc');

      for (const [f, m] of [['data', 0o750], ['logs', 0o750], ['settings/credentials', 0o700]] as const) {
        expect(ownerName(join(emcc, f)), `${f}'s owner`).toBe('emcc');
        expect(mode(join(emcc, f)), `${f}'s mode`).toBe(m);
      }
      const credentials = sudo(['find', join(emcc, 'settings', 'credentials'), '-type', 'f']).out.trim().split('\n').filter(Boolean);
      for (const f of credentials) expect(mode(f), `${f}: 0600`).toBe(0o600);
      for (const f of ['.', 'app', 'app/emc2-app.jar', 'settings', 'settings/emcc.properties', 'plugins', 'runtime/bin/java']) {
        expect(ownerName(join(emcc, f)), `${f} stays root's`).toBe('root');
        expect(writableByAccount(join(emcc, f)), `${f} read-only to emcc`).toBe(false);
      }
      for (const f of ['data', 'logs', 'settings/credentials']) expect(writableByAccount(join(emcc, f)), `${f} writable to emcc`).toBe(true);
      expect(log(), 'no warning about readable credentials').not.toMatch(/can be read by other users/);

      if (run('selinuxenabled', []).status === 0) {
        const label = (f: string) => run('ls', ['-Zd', join(emcc, f)]).out;
        expect(label('runtime/bin/java')).toContain(':bin_t:');
        expect(label('tools/ffmpeg/ffmpeg')).toContain(':bin_t:');
        expect(label('data')).toContain(':var_lib_t:');
        expect(label('settings/credentials')).toContain(':var_lib_t:');
        expect(label('logs')).toContain(':var_log_t:');
        expect(label('app/emc2-app.jar')).toContain(':usr_t:');
      } else note('SELinux is off: its labels not checked');

      const again = script('service-install.sh');
      expect(again.status, 'a second install').toBe(1);
      expect(again.out).toContain('installed already');
    });

    let layerId = '';
    await test.step('a stop is the orderly shutdown, and the picture is kept', async () => {
      const live = await LiveClient.open(base);
      try {
        await live.subscribe();
        const layer = createLayer('ITA T7 service');
        expect((await live.change(layer)).outcome).toBe('applied');
        layerId = layer.entityId;
      } finally {
        await live.close();
      }
      const from = log().length;
      const start = Date.now();
      const stop = sudo(['systemctl', 'stop', 'emcc']);
      const took = Date.now() - start;
      note(`stop took ${took} ms`);
      expect(stop.status, stop.out).toBe(0);
      expect(took, 'well within the 60 s systemd gives it').toBeLessThan(30_000);
      expect(show('ActiveState', 'Result')).toMatchObject({ ActiveState: 'inactive', Result: 'success' });
      const tail = log().slice(from);
      for (const line of tail.trimEnd().split('\n').slice(-14)) note(`stop log: ${line.slice(0, 200)}`);
      const at = (what: RegExp) => tail.search(what);
      expect(at(/Commencing graceful shutdown/), 'Spring\'s graceful shutdown').toBeGreaterThanOrEqual(0);
      expect(at(/ECore stopped/), '"ECore stopped"').toBeGreaterThan(at(/Commencing graceful shutdown/));
      expect(tail.trimEnd().split('\n').at(-1), 'ECore stopped is the last line').toMatch(/ECore stopped/);
      expect(tail.split('\n').filter((l) => / ERROR /.test(l)), 'no ERROR line in the stop').toEqual([]);

      expect(sudo(['systemctl', 'start', 'emcc']).status).toBe(0);
      await upWithin(base, 90_000);
      const live2 = await LiveClient.open(base);
      try {
        const snapshot = await live2.subscribe();
        expect(snapshot.layers.map((l: { id: string }) => l.id), 'the layer kept across the stop').toContain(layerId);
      } finally {
        await live2.close();
      }
    });

    await test.step('a killed process is started again after about 10 s; systemctl restart restarts it', async () => {
      const { MainPID: before, NRestarts: restarts } = show('MainPID', 'NRestarts');
      expect(sudo(['kill', '-KILL', before]).status).toBe(0);
      const killed = Date.now();
      let after = '';
      await expect
        .poll(() => {
          after = show('MainPID').MainPID;
          return after !== '0' && after !== before;
        }, { message: 'a new process', timeout: 40_000, intervals: [250] })
        .toBe(true);
      const seconds = (Date.now() - killed) / 1000;
      note(`a new process ${seconds.toFixed(1)} s after the kill`);
      expect(seconds, 'RestartSec=10').toBeGreaterThanOrEqual(9);
      expect(seconds).toBeLessThan(20);
      expect(Number(show('NRestarts').NRestarts), 'counted as a restart').toBe(Number(restarts) + 1);
      await upWithin(base, 90_000);

      const pid = show('MainPID').MainPID;
      const restart = sudo(['systemctl', 'restart', 'emcc']);
      expect(restart.status, restart.out).toBe(0);
      expect(show('MainPID').MainPID, 'a new process after restart').not.toBe(pid);
      await upWithin(base, 90_000);
    });

    await test.step('uninstalled: the unit gone, data/, logs/ and settings/ kept', async () => {
      const uninstall = script('service-uninstall.sh');
      note(`uninstall: ${uninstall.out.trim().replace(/\n/g, ' | ')}`);
      expect(uninstall.status, uninstall.out).toBe(0);
      expect(unitExists(), 'no unit').toBe(false);
      expect(await isUp(base), 'not listening').toBe(false);
      for (const f of ['data', 'logs', 'settings/credentials', 'settings/emcc.properties']) expect(existsSync(join(emcc, f)), `${f} kept`).toBe(true);
      expect(account(), 'the account stays').not.toBe('');
      const kept = sudo(['find', join(emcc, 'data'), '-type', 'f']).out.trim().split('\n').filter(Boolean);
      note(`data/ after the uninstall: ${kept.length} files`);
      expect(kept.length, 'the data kept').toBeGreaterThan(0);
      const again = script('service-uninstall.sh');
      expect(again.status).toBe(1);
      expect(again.out).toContain('There is no service emcc');
    });

    await test.step('a port below 1024 gets CAP_NET_BIND_SERVICE and nothing more', async () => {
      const low = [981, 982, 983, 984, 985].find((p) => run('ss', ['-Hltn', `sport = :${p}`]).out.trim() === '');
      expect(low, 'a free port below 1024').toBeDefined();
      setting([`server.port=${low}`]);
      const install = script('service-install.sh');
      expect(install.status, install.out).toBe(0);
      expect(install.out).toContain(`Port ${low} is below 1024: the service gets CAP_NET_BIND_SERVICE.`);
      await upWithin(`http://127.0.0.1:${low}`, 90_000);
      expect(show('CapabilityBoundingSet', 'AmbientCapabilities', 'User')).toMatchObject({ CapabilityBoundingSet: 'cap_net_bind_service', AmbientCapabilities: 'cap_net_bind_service', User: 'emcc' });
      const capEff = readFileSync(`/proc/${show('MainPID').MainPID}/status`, 'utf8').match(/^CapEff:\s*(\w+)/m)?.[1];
      expect(capEff, 'only CAP_NET_BIND_SERVICE (bit 10) in effect').toBe('0000000000000400');
      expect(script('service-uninstall.sh').status).toBe(0);
    });
  } finally {
    // Only the test's own unit and folder.
    if (emcc && existsSync('/etc/systemd/system/emcc.service') && readFileSync('/etc/systemd/system/emcc.service', 'utf8').includes(`WorkingDirectory=${emcc}\n`)) script('service-uninstall.sh');
    if (folder.startsWith('/opt/ita-svc-')) sudo(['rm', '-rf', folder]);
    if (madeAccount && !unitExists()) {
      sudo(['userdel', 'emcc']);
      if (run('getent', ['group', 'emcc']).status === 0) sudo(['groupdel', 'emcc']);
    }
  }
});
