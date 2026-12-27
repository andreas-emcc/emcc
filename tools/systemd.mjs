// The Linux release's service (M12 B3, point 13, ADR-0063 point 7): service/service-install.sh writes the systemd
// unit "emcc" for the folder it sits in, and service/service-uninstall.sh removes it. Both run as root.
// The service runs as the system account "emcc": the folder is read-only to it, and it writes only data/, logs/ and
// settings/credentials/ (files 0600), as on Windows. Restart on failure; a stop is SIGTERM, which runs the same
// orderly shutdown as Ctrl+C; systemd's hardening; a port below 1024 only with CAP_NET_BIND_SERVICE.

export const SERVICE = 'emcc';
export const ACCOUNT = 'emcc';
export const UNIT = `/etc/systemd/system/${SERVICE}.service`;
export const STOP_TIMEOUT_S = 60;

/** The unit file's text for an emcc folder and its Java; `lowPort` adds the one capability a port below 1024 needs. */
export function unitFile({ emcc, java, lowPort = false }) {
  const caps = lowPort ? 'CAP_NET_BIND_SERVICE' : '';
  return [
    '# emcc as a systemd service, written by service/service-install.sh (ADR-0063 point 7). To change it:',
    '# service/service-uninstall.sh, then service/service-install.sh again.',
    '[Unit]',
    'Description=emcc command and control server',
    'Documentation=file://' + emcc + '/README.txt',
    'After=network-online.target',
    'Wants=network-online.target',
    '',
    '[Service]',
    'Type=simple',
    `User=${ACCOUNT}`,
    `Group=${ACCOUNT}`,
    `WorkingDirectory=${emcc}`,
    // The same server, Java and settings as ./start.sh without arguments; out of memory, the JVM ends and is restarted.
    `ExecStart=${java} -XX:+ExitOnOutOfMemoryError -jar ${emcc}/app/emc2-app.jar`,
    // SIGTERM runs the orderly shutdown; the JVM then exits with 143, which is a normal stop.
    'KillSignal=SIGTERM',
    `TimeoutStopSec=${STOP_TIMEOUT_S}`,
    'SuccessExitStatus=143',
    'Restart=on-failure',
    'RestartSec=10',
    'UMask=0077',
    // Hardening: the folder is read-only to the service except where it writes; no privileges, no other users' homes.
    'NoNewPrivileges=yes',
    'ProtectSystem=strict',
    'ProtectHome=read-only',
    `ReadWritePaths=${emcc}/data ${emcc}/logs ${emcc}/settings/credentials`,
    'PrivateTmp=yes',
    'PrivateDevices=yes',
    'ProtectKernelTunables=yes',
    'ProtectKernelModules=yes',
    'ProtectKernelLogs=yes',
    'ProtectControlGroups=yes',
    'ProtectClock=yes',
    'ProtectHostname=yes',
    'RestrictSUIDSGID=yes',
    'RestrictRealtime=yes',
    'RestrictNamespaces=yes',
    'LockPersonality=yes',
    'SystemCallArchitectures=native',
    'RestrictAddressFamilies=AF_INET AF_INET6 AF_UNIX',
    `CapabilityBoundingSet=${caps}`,
    `AmbientCapabilities=${caps}`,
    '',
    '[Install]',
    'WantedBy=multi-user.target',
    '',
  ].join('\n');
}

/** service/service-install.sh: checks, the account, the folder's permissions, the unit, and the start. */
export function installScript() {
  const unit = unitFile({ emcc: '$EMCC', java: '$JAVA', lowPort: false }).split('\n')
    .map((l) => l.replace(/^(CapabilityBoundingSet|AmbientCapabilities)=$/, '$1=$CAPS'));
  return [
    '#!/bin/sh',
    `# Installs emcc as the systemd service "${SERVICE}" (ADR-0063 point 7). Run it as root: sudo service/service-install.sh`,
    '# The service:',
    '#   - runs the same server, Java and settings as ./start.sh: settings/emcc.properties decides the login, the port',
    '#     and HTTPS; the Java is EMCC_JAVA_HOME when it is set here, else the runtime folder;',
    `#   - starts at boot and runs as the system account "${ACCOUNT}", made here when it does not exist;`,
    '#   - restarts after a failure, after 10 s;',
    `#   - stops with the server's orderly shutdown (SIGTERM, as Ctrl+C), and is killed only after ${STOP_TIMEOUT_S} s;`,
    '#   - logs to logs/emcc.log as always; the journal gets the same log (emcc writes it to its output too), with',
    '#     systemd\'s start and stop lines and any failure before logs/emcc.log is open: journalctl -u emcc.',
    `# The account may read this folder and change only data/, logs/ and settings/credentials/ (files 0600, the folder`,
    '# 0700); settings/emcc.properties stays root\'s. A port below 1024 gets CAP_NET_BIND_SERVICE, nothing more.',
    '# No secret goes into the unit: the login\'s secret stays in settings/credentials/ (ADR-0060).',
    '# To change the service: service/service-uninstall.sh, then this script again.',
    'set -eu',
    'EMCC=$(cd "$(dirname "$0")/.." && pwd)',
    'cd "$EMCC"',
    '[ "$(id -u)" = 0 ] || { echo "Run this as root: sudo service/service-install.sh"; exit 1; }',
    'command -v systemctl >/dev/null 2>&1 || { echo "There is no systemctl: this script needs systemd."; exit 1; }',
    '[ -f app/emc2-app.jar ] || { echo "There is no app folder in $EMCC, so the zip is not unpacked. Unpack the whole zip first."; exit 1; }',
    `if [ -e ${UNIT} ] || systemctl cat ${SERVICE}.service >/dev/null 2>&1; then echo "The service ${SERVICE} is installed already. Remove it first with service/service-uninstall.sh."; exit 1; fi`,
    'case "$EMCC" in (*[[:space:]]*) echo "The folder\'s path has a space, which systemd\'s unit cannot take here: move it, e.g. to /opt/emcc."; exit 1;; esac',
    'JAVA="$EMCC/runtime/bin/java"',
    '[ -z "${EMCC_JAVA_HOME:-}" ] || JAVA="$EMCC_JAVA_HOME/bin/java"',
    '[ -x "$JAVA" ] || { echo "There is no $JAVA. EMCC_JAVA_HOME must name a Java 25 or later, or be unset to use the runtime folder."; exit 1; }',
    // The login: as ./start.sh without arguments, the settings decide; the service sees no environment set here.
    'if ! grep -qs "^emc2.login.mode=none" settings/emcc.properties; then',
    '  grep -qs "^emc2.login.oidc.issuer-uri=." settings/emcc.properties || { echo "settings/emcc.properties sets no login. Set emc2.login.oidc.issuer-uri there, or emc2.login.mode=none for no login on this computer only, then install again."; exit 1; }',
    '  grep -qs "^emc2.login.oidc.client-secret=." settings/credentials/login.properties || { echo "No client secret: put emc2.login.oidc.client-secret in settings/credentials/login.properties. The service does not see environment variables set here."; exit 1; }',
    'fi',
    '[ -f application-local.properties ] && echo "Also read: application-local.properties, which is deprecated: move its lines to settings/emcc.properties and its secrets to settings/credentials/."',
    'PORT=$(sed -n "s/^server\\.port=\\([0-9][0-9]*\\).*/\\1/p" settings/emcc.properties 2>/dev/null | tail -1)',
    'CAPS=""',
    'if [ -n "$PORT" ] && [ "$PORT" -lt 1024 ]; then CAPS=CAP_NET_BIND_SERVICE; echo "Port $PORT is below 1024: the service gets CAP_NET_BIND_SERVICE."; fi',
    `if ! id -u ${ACCOUNT} >/dev/null 2>&1; then`,
    `  echo "Making the system account ${ACCOUNT}"`,
    `  useradd --system --user-group --no-create-home --home-dir /nonexistent --shell /sbin/nologin ${ACCOUNT}`,
    'fi',
    'mkdir -p data logs settings/credentials',
    `chown -R ${ACCOUNT}:${ACCOUNT} data logs settings/credentials`,
    'chmod 0750 data logs',
    'chmod 0700 settings/credentials',
    'find settings/credentials -type f -exec chmod 0600 {} +',
    // The rest stays as unpacked; the account must be able to reach and read it (not a 0700 home folder above it).
    `if ! runuser -u ${ACCOUNT} -- test -r "$EMCC/app/emc2-app.jar" || ! runuser -u ${ACCOUNT} -- test -x "$JAVA"; then`,
    `  echo "The account ${ACCOUNT} cannot read $EMCC (a folder above it is closed to others?). Unpack emcc where others may read, e.g. /opt/emcc."`,
    `  chown -R root:root data logs settings/credentials; exit 1`,
    'fi',
    // SELinux (enforcing on RHEL): systemd may run only programs labelled as such; label the runtime's programs.
    'if command -v selinuxenabled >/dev/null 2>&1 && selinuxenabled; then',
    '  echo "SELinux is on: labelling the runtime\'s programs bin_t and the rest usr_t, as for a program under /opt"',
    '  chcon -R -t usr_t "$EMCC"',
    '  chcon -R -t bin_t "$EMCC/runtime/bin"',
    '  [ ! -d "$EMCC/tools/ffmpeg" ] || chcon -R -t bin_t "$EMCC/tools/ffmpeg"',
    '  chcon -R -t var_lib_t "$EMCC/data" "$EMCC/settings/credentials"',
    '  chcon -R -t var_log_t "$EMCC/logs"',
    'fi',
    `cat > ${UNIT} <<UNIT`,
    ...unit,
    'UNIT',
    `chmod 0644 ${UNIT}`,
    'systemctl daemon-reload',
    `systemctl enable --now ${SERVICE}.service || { echo "Installed, but it did not start: journalctl -u ${SERVICE} and logs/emcc.log say why."; exit 1; }`,
    `echo "The service ${SERVICE} is installed and starting. When it is ready, logs/emcc.log says \\"emcc ready at <address>\\"."`,
    `echo "It starts at every boot. Stop or start it with: sudo systemctl stop ${SERVICE} / sudo systemctl start ${SERVICE}"`,
    '',
  ].join('\n');
}

/** service/service-uninstall.sh: stops the service (the orderly shutdown) and removes the unit; the data stays. */
export function uninstallScript() {
  return [
    '#!/bin/sh',
    `# Removes the systemd service "${SERVICE}" (ADR-0063 point 7). Run it as root. data/, logs/ and settings/ stay,`,
    `# and so does the account ${ACCOUNT}, which owns data/, logs/ and settings/credentials/.`,
    'set -eu',
    'EMCC=$(cd "$(dirname "$0")/.." && pwd)',
    '[ "$(id -u)" = 0 ] || { echo "Run this as root: sudo service/service-uninstall.sh"; exit 1; }',
    `[ -e ${UNIT} ] || { echo "There is no service ${SERVICE} (${UNIT})."; exit 1; }`,
    `grep -q "^WorkingDirectory=$EMCC\\$" ${UNIT} || { echo "The service ${SERVICE} runs another emcc folder: $(sed -n 's/^WorkingDirectory=//p' ${UNIT}). Run that folder's script."; exit 1; }`,
    `echo "Stopping ${SERVICE} (the server shuts down in order; at most ${STOP_TIMEOUT_S} s)"`,
    `systemctl disable --now ${SERVICE}.service || true`,
    `rm -f ${UNIT}`,
    'systemctl daemon-reload',
    `systemctl reset-failed ${SERVICE}.service 2>/dev/null || true`,
    `echo "The service ${SERVICE} is removed. data/, logs/ and settings/ are kept, owned by ${ACCOUNT}; settings/credentials/"`,
    `echo "stays readable by ${ACCOUNT} and root only. To start emcc in a terminal again: sudo chown -R \\$USER data logs settings/credentials; ./start.sh"`,
    '',
  ].join('\n');
}
