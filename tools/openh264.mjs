// Cisco's OpenH264 binary for the Linux release's ffmpeg (CR-0066, M12 B3).
// The binary is never shipped. The Linux release has install-openh264.sh, which the admin runs: it downloads Cisco's
// file from Cisco only then, after the admin accepts Cisco's licence, and puts the library into tools/ffmpeg/ under
// the name ffmpeg loads (owner AWW, 2026-12-20: the admin running it is the admin downloading; no hash check in the
// script). emcc's server never downloads it. The build host gets the same file the same way (--dest).

export const OPENH264_VERSION = '2.7.0';
/** The library's major version, in Cisco's file name and in its soname. */
export const OPENH264_SO_MAJOR = 8;
export const OPENH264_SONAME = `libopenh264.so.${OPENH264_SO_MAJOR}`;
export const OPENH264_FILE = `libopenh264-${OPENH264_VERSION}-linux64.${OPENH264_SO_MAJOR}.so.bz2`;
export const OPENH264_URL = `https://ciscobinary.openh264.org/${OPENH264_FILE}`;
/** The SHA-256 of the unpacked library, as Cisco publishes it (…linux64.8.so.signed.sha256.txt): BUILD.txt names it for ECore's
 * check (CR-0066 point 3) and the Linux build checks the build host's copy; install-openh264.sh checks no hash (owner AWW). */
export const OPENH264_SO_SHA256 = '1522f873a482923c5ec018a4415e1866898197528828c50f90fd300c94620df3';
export const OPENH264_LICENSE_URL = 'https://www.openh264.org/BINARY_LICENSE.txt';
export const OPENH264_CREDIT = 'OpenH264 Video Codec provided by Cisco Systems, Inc.';
export const INSTALL_SCRIPT = 'install-openh264.sh';

/** The text of install-openh264.sh, which sits in the Linux release's root folder. */
export function installScript() {
  return [
    '#!/bin/sh',
    `# Installs Cisco's OpenH264 ${OPENH264_VERSION} for emcc's ffmpeg, which converts video to H.264 with it.`,
    '# emcc does not ship it: this script downloads it from Cisco when you run it, after you accept Cisco\'s licence.',
    `#   ./${INSTALL_SCRIPT}                         asks you to accept Cisco's licence, then downloads and installs`,
    `#   ./${INSTALL_SCRIPT} --accept-cisco-license  the same without the question`,
    `#   ./${INSTALL_SCRIPT} --file <path>           installs a copy you downloaded yourself (${OPENH264_FILE}),`,
    '#                                               e.g. on a computer without internet',
    `#   ./${INSTALL_SCRIPT} --dest <folder>         installs into that folder instead of tools/ffmpeg/`,
    '# Restart emcc afterwards. To stop using it, set emcc\'s OpenH264 setting off or delete the file.',
    'set -eu',
    `VERSION=${OPENH264_VERSION}`,
    `FILE=${OPENH264_FILE}`,
    `URL=${OPENH264_URL}`,
    `LICENSE=${OPENH264_LICENSE_URL}`,
    `SONAME=${OPENH264_SONAME}`,
    'ACCEPT=no; LOCAL=""; DEST=""',
    'while [ $# -gt 0 ]; do',
    '  case "$1" in',
    '    --accept-cisco-license) ACCEPT=yes; shift;;',
    '    --file) [ $# -ge 2 ] || { echo "Give the file after --file"; exit 2; }; LOCAL="$2"; shift 2;;',
    '    --dest) [ $# -ge 2 ] || { echo "Give the folder after --dest"; exit 2; }; DEST="$2"; shift 2;;',
    `    -h|--help) sed -n '2,10p' "$0" | sed 's/^# \\{0,1\\}//'; exit 0;;`,
    '    *) echo "Unknown option: $1 (see --help)"; exit 2;;',
    '  esac',
    'done',
    'HERE=$(cd "$(dirname "$0")" && pwd)',
    'if [ -z "$DEST" ]; then',
    '  DEST="$HERE/tools/ffmpeg"',
    '  [ -d "$DEST" ] || { echo "There is no tools/ffmpeg folder next to this script: run it in the unpacked emcc folder, or give --dest."; exit 1; }',
    'fi',
    'mkdir -p "$DEST"',
    'command -v bunzip2 >/dev/null 2>&1 || { echo "bunzip2 is needed (the bzip2 package)."; exit 1; }',
    'echo "This installs Cisco\'s OpenH264 $VERSION binary, $FILE, into $DEST/$SONAME."',
    `echo "${OPENH264_CREDIT}"`,
    'echo "Cisco\'s licence for the binary: $LICENSE"',
    'echo "Cisco pays the H.264 patent royalties for its binary only as that licence says. emcc does not ship the binary."',
    'if [ "$ACCEPT" != yes ]; then',
    '  if [ -t 0 ]; then',
    '    printf "Do you accept Cisco\'s licence for the OpenH264 binary? [y/N] "',
    '    read -r ANSWER || ANSWER=""',
    '    case "$ANSWER" in (y|Y|yes|Yes|YES) ;; (*) echo "Not installed."; exit 1;; esac',
    '  else',
    '    echo "Not installed: accept Cisco\'s licence with --accept-cisco-license, or run this in a terminal to be asked."; exit 1',
    '  fi',
    'fi',
    'WORK=$(mktemp -d "$DEST/.openh264.XXXXXX")',
    'trap \'rm -rf "$WORK"\' EXIT',
    'if [ -n "$LOCAL" ]; then',
    '  [ -f "$LOCAL" ] || { echo "No such file: $LOCAL"; exit 1; }',
    '  cp "$LOCAL" "$WORK/$FILE"',
    'elif command -v curl >/dev/null 2>&1; then',
    '  echo "Downloading $URL"',
    '  curl -fsSL --proto =https -o "$WORK/$FILE" "$URL" || { echo "The download failed. Download $URL yourself and give it with --file."; exit 1; }',
    'elif command -v wget >/dev/null 2>&1; then',
    '  echo "Downloading $URL"',
    '  wget -q --https-only -O "$WORK/$FILE" "$URL" || { echo "The download failed. Download $URL yourself and give it with --file."; exit 1; }',
    'else',
    '  echo "Neither curl nor wget is here. Download $URL yourself and give it with --file."; exit 1',
    'fi',
    'case "$FILE" in (*.bz2) bunzip2 -q "$WORK/$FILE" || { echo "This is not a bzip2 file: $FILE"; exit 1; };; esac',
    'SO="$WORK/${FILE%.bz2}"',
    'if [ "$(head -c 4 "$SO" | od -An -c | tr -d \' \')" != "177ELF" ]; then echo "The file is not a Linux library."; exit 1; fi',
    'chmod 0644 "$SO"',
    'mv -f "$SO" "$DEST/$SONAME"',
    'echo "Installed: $DEST/$SONAME. Restart emcc to use it."',
    '',
  ].join('\n');
}
