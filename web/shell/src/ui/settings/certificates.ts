/**
 * Owner AQI (M11): what `GET /api/settings/certificates` answers (server/app CertificatesController), and the rows of the list, for Settings ›
 * Certificates. Read only; never a path or a password.
 */

/** One certificate, as `ecore/plugin/CertificateDetails` gives it. */
export interface CertificateDetails {
  readonly subject: string;
  readonly issuer: string;
  /** Hex. */
  readonly serial: string;
  readonly notBeforeMillis: number;
  readonly notAfterMillis: number;
  readonly state: 'valid' | 'soon' | 'expired' | 'not-yet';
  /** `DNS:…`, `IP:…`, `email:…`, `URI:…`. */
  readonly hostNames: readonly string[];
  readonly keyUsage: readonly string[];
  readonly extendedKeyUsage: readonly string[];
  readonly ca: boolean;
  readonly signatureAlgorithm: string;
  readonly keyType: string;
  /** Bits; 0 where the key has none to tell. */
  readonly keySize: number;
  readonly sha256: string;
}

/** A place in a plugin's settings that names a credential: a link's. */
export interface CredentialUse {
  readonly pluginId: string;
  readonly plugin: string;
  /** A JSON pointer, such as `/links/0/credential`. */
  readonly at: string;
  /** The list item's `name`, or empty. */
  readonly item: string;
  /** C11: the field is empty, so the link uses the credential of its own name (absent from servers before C11). */
  readonly implicit?: boolean;
}

export interface TlsCredentialCertificates {
  readonly name: string;
  readonly setting: string;
  readonly error: string | null;
  /** The client chain, its own certificate first. */
  readonly identity: readonly CertificateDetails[];
  readonly trusted: readonly CertificateDetails[];
  readonly usedBy: readonly CredentialUse[];
}

export interface InstalledCertificates {
  readonly atMillis: number;
  readonly credentials: readonly TlsCredentialCertificates[];
  /** The HTTPS server's chain; null over plain HTTP. */
  readonly https: { readonly chain: readonly CertificateDetails[]; readonly error: string | null } | null;
}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

/** C11 (CR-0064): an uploaded store, its file in Base64. The password goes in the request body only. */
export interface ImportPart {
  readonly format: 'pkcs12' | 'jks' | 'pem';
  readonly file: string;
  /** A PEM identity's private key. */
  readonly privateKey?: string;
  readonly password?: string;
  /** The key to use where a key store holds several. */
  readonly alias?: string;
}

/** C11: what Check and Import send (`POST /api/settings/certificates/check`, `/import`). */
export interface ImportRequest {
  readonly kind: 'tls' | 'https';
  readonly name?: string;
  readonly trust?: ImportPart;
  readonly identity?: ImportPart;
  readonly replace?: boolean;
  readonly confirmSoon?: boolean;
}

/** C11: what a check found, or what an import did. Never a password or a path. */
export interface ImportAnswer {
  readonly written: boolean;
  readonly kind: 'tls' | 'https';
  readonly name: string | null;
  readonly replaces: boolean;
  readonly identity: readonly CertificateDetails[];
  readonly trusted: readonly CertificateDetails[];
  readonly warnings: readonly string[];
  /** What the admin confirms before the import. */
  readonly confirm: readonly ('replace' | 'expires-soon')[];
  readonly applies: 'new-handshakes' | 'new-connections' | 'next-start';
  readonly httpsAddress: string | null;
}

/** The answer if it has the shape the import form reads, else null. */
export function importAnswerOf(value: unknown): ImportAnswer | null {
  if (!isObject(value) || typeof value.written !== 'boolean' || (value.kind !== 'tls' && value.kind !== 'https')
    || !Array.isArray(value.identity) || !Array.isArray(value.trusted) || !Array.isArray(value.warnings)
    || !Array.isArray(value.confirm) || typeof value.applies !== 'string') return null;
  return value as unknown as ImportAnswer;
}

/** The answer if it has the shape this page reads, else null. */
export function certificatesOf(value: unknown): InstalledCertificates | null {
  if (!isObject(value) || typeof value.atMillis !== 'number' || !Array.isArray(value.credentials)) return null;
  const https = value.https;
  if (https !== null && !(isObject(https) && Array.isArray(https.chain))) return null;
  const credentialsOk = value.credentials.every((c) => isObject(c) && typeof c.name === 'string'
    && Array.isArray(c.identity) && Array.isArray(c.trusted) && Array.isArray(c.usedBy));
  return credentialsOk ? value as unknown as InstalledCertificates : null;
}

/** One row of the list: a certificate where it is installed, or a credential that cannot be read. */
export interface CertificateRow {
  readonly key: string;
  /** The HTTPS server, or the credential's name. */
  readonly where: string;
  /** Its place: "Server certificate", "Client certificate", "CA in the client chain (2 of 3)", "Trusted CA". */
  readonly place: string;
  readonly certificate: CertificateDetails | null;
  readonly error: string | null;
  /** What uses it: the HTTPS server, or the links naming its credential. */
  readonly usedBy: readonly string[];
}

const HTTPS = 'HTTPS server';

const useText = (u: CredentialUse) =>
  `${u.plugin}${u.item === '' ? '' : `: ${u.item}`} (${u.at}${u.implicit === true ? ', empty: the link\'s name' : ''})`;

/** The list's rows, in the answer's order: the HTTPS server first, then the credentials by name. */
export function certificateRows(answer: InstalledCertificates): readonly CertificateRow[] {
  const rows: CertificateRow[] = [];
  if (answer.https !== null) {
    const chain = answer.https.chain;
    if (answer.https.error !== null) {
      rows.push({ key: 'https', where: HTTPS, place: 'Server certificate', certificate: null, error: answer.https.error, usedBy: [] });
    }
    chain.forEach((c, i) => {
      rows.push({
        key: `https/${String(i)}`, where: HTTPS, certificate: c, error: null, usedBy: ['The server\'s HTTPS'],
        place: i === 0 ? 'Server certificate' : `CA in the server's chain (${String(i + 1)} of ${String(chain.length)})`,
      });
    });
  }
  for (const t of answer.credentials) {
    const usedBy = t.usedBy.map(useText);
    if (t.error !== null) {
      rows.push({ key: `${t.name}/error`, where: t.name, place: 'Cannot be read', certificate: null, error: t.error, usedBy });
      continue;
    }
    t.identity.forEach((c, i) => {
      rows.push({
        key: `${t.name}/identity/${String(i)}`, where: t.name, certificate: c, error: null, usedBy,
        place: i === 0 ? 'Client certificate' : `CA in the client chain (${String(i + 1)} of ${String(t.identity.length)})`,
      });
    });
    t.trusted.forEach((c, i) => {
      rows.push({ key: `${t.name}/trusted/${String(i)}`, where: t.name, place: 'Trusted CA', certificate: c, error: null, usedBy });
    });
  }
  return rows;
}

/** The subject's common name, else the whole subject. */
export const commonName = (subject: string): string => /(?:^|,)CN=((?:\\.|[^,])*)/.exec(subject)?.[1]?.replace(/\\(.)/g, '$1') ?? subject;
