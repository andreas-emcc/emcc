// Tests for tools/systemd.mjs: the Linux service's unit and its two scripts (M12 B3, ADR-0063 point 7). They read the
// texts; the scripts' syntax is checked with sh -n where there is a sh. The real install runs on the Linux test host.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import test from 'node:test';
import { ACCOUNT, installScript, SERVICE, UNIT, uninstallScript, unitFile } from './systemd.mjs';

const lines = (text) => text.split('\n');
const sh = spawnSync('sh', ['-c', 'true']).status === 0;

test('the unit runs the release\'s Java as the account, stops with SIGTERM and writes only its three folders', () => {
  const u = lines(unitFile({ emcc: '/opt/emcc', java: '/opt/emcc/runtime/bin/java' }));
  for (const l of [
    `User=${ACCOUNT}`, 'WorkingDirectory=/opt/emcc',
    'ExecStart=/opt/emcc/runtime/bin/java -XX:+ExitOnOutOfMemoryError -jar /opt/emcc/app/emc2-app.jar',
    'KillSignal=SIGTERM', 'TimeoutStopSec=60', 'SuccessExitStatus=143', 'Restart=on-failure',
    'ProtectSystem=strict', 'NoNewPrivileges=yes',
    'ReadWritePaths=/opt/emcc/data /opt/emcc/logs /opt/emcc/settings/credentials',
    'CapabilityBoundingSet=', 'AmbientCapabilities=', 'WantedBy=multi-user.target',
  ]) assert.ok(u.includes(l), l);
  assert.ok(!u.some((l) => /MemoryDenyWriteExecute/.test(l)), 'the JVM writes code, so not that');
  const low = lines(unitFile({ emcc: '/opt/emcc', java: 'j', lowPort: true }));
  assert.ok(low.includes('CapabilityBoundingSet=CAP_NET_BIND_SERVICE') && low.includes('AmbientCapabilities=CAP_NET_BIND_SERVICE'));
});

test('the install script checks first, makes the account, limits the folders and writes the unit from the folder', () => {
  const s = installScript();
  assert.match(s, /^#!\/bin\/sh\n/);
  assert.ok(!/\r/.test(s));
  for (const want of [
    '[ "$(id -u)" = 0 ]', `systemctl cat ${SERVICE}.service`, 'emc2.login.oidc.client-secret=.', 'emc2.login.mode=none',
    `useradd --system --user-group --no-create-home --home-dir /nonexistent --shell /sbin/nologin ${ACCOUNT}`,
    'chmod 0700 settings/credentials', 'find settings/credentials -type f -exec chmod 0600 {} +',
    `cat > ${UNIT} <<UNIT`, 'WorkingDirectory=$EMCC', 'CapabilityBoundingSet=$CAPS', `systemctl enable --now ${SERVICE}.service`,
  ]) assert.ok(s.includes(want), want);
  // The checks come before anything changes.
  assert.ok(s.indexOf('client-secret=.') < s.indexOf('useradd'));
  assert.ok(s.indexOf('installed already') < s.indexOf('useradd'));
});

test('the uninstall script removes only its own folder\'s unit and keeps the data', () => {
  const s = uninstallScript();
  assert.ok(s.includes('grep -q "^WorkingDirectory=$EMCC\\$"'));
  assert.ok(s.includes(`systemctl disable --now ${SERVICE}.service`) && s.includes(`rm -f ${UNIT}`));
  assert.ok(!/rm -rf|userdel/.test(s), 'no data and no account removed');
});

test('both scripts are valid sh', { skip: sh ? false : 'no sh' }, () => {
  for (const s of [installScript(), uninstallScript()]) {
    const r = spawnSync('sh', ['-n'], { input: s, encoding: 'utf8' });
    assert.equal(r.status, 0, r.stderr);
  }
});
