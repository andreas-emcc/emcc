/**
 * Settings › Certificates (owner AQI, M11): every certificate installed on the server. The list has the
 * HTTPS server's chain and each TLS credential's client chain and trusted CAs; choosing one shows all its properties
 * and the links that use its credential. Never a path or a password: the server sends none. Read when the entry opens
 * and on Read again. Import… and Replace… open the import (C11, CR-0064; {@link CertificateImportForm}).
 */
import { Button, Chip, Notice } from '@emc2/plugin-sdk';
import { useEffect, useState } from 'react';
import { CertificateImportForm, type ImportPreset } from './CertificateImportForm.tsx';
import type { SettingsApi } from './api.ts';
import { certificateRows, commonName, type CertificateDetails, type CertificateRow, type InstalledCertificates } from './certificates.ts';

const day = (ms: number) => new Date(ms).toISOString().slice(0, 10);
const time = (ms: number) => `${new Date(ms).toISOString().slice(0, 16).replace('T', ' ')} UTC`;

const STATE_CHIP = {
  valid: <Chip tone="ok" label="valid" />,
  soon: <Chip tone="warning" label="expires soon" />,
  expired: <Chip tone="error" label="expired" />,
  'not-yet': <Chip tone="warning" label="not yet valid" />,
} as const;

const list = (items: readonly string[]) => (items.length === 0 ? <span className="muted">none</span> : items.join(', '));

export function CertificatesEntry({ api }: { readonly api: SettingsApi }) {
  const [answer, setAnswer] = useState<InstalledCertificates | null>(null);
  const [failed, setFailed] = useState<string | null>(null);
  const [chosen, setChosen] = useState<string | null>(null);
  /** Each Read again asks once more; busy until the last ask's answer is in. */
  const [round, setRound] = useState(0);
  const [answered, setAnswered] = useState(-1);
  const [importing, setImporting] = useState<ImportPreset | null>(null);
  const busy = answered !== round;

  useEffect(() => {
    let shown = true;
    void api.certificates().then((got) => {
      if (!shown) return;
      setAnswered(round);
      if (got.ok) {
        setAnswer(got.value);
        setFailed(null);
      } else {
        setFailed(got.message);
      }
    });
    return () => { shown = false; };
  }, [api, round]);

  const rows = answer === null ? [] : certificateRows(answer);
  const shown = rows.find((r) => r.key === chosen) ?? null;
  return (
    <section className="settings-section settings-certificates" aria-labelledby="settings-certificates">
      <h2 id="settings-certificates">Certificates</h2>
      <p className="muted">
        Every certificate installed on the server: the HTTPS server's and each TLS credential's in settings/credentials/. Import one, or
        replace one, here; a file changed by hand in that folder applies at the next start.
      </p>
      {failed !== null && <Notice severity="error">{failed}</Notice>}
      {answer !== null && rows.length === 0 && (
        <p className="muted">No certificates: the server runs over plain HTTP and has no TLS credentials.</p>
      )}
      {rows.length > 0 && (
        <div className="settings-table-scroll">
          <table className="settings-certificate-table">
            <caption className="visually-hidden">Installed certificates</caption>
            <thead>
              <tr>
                <th scope="col">Certificate</th>
                <th scope="col">Installed for</th>
                <th scope="col">Place</th>
                <th scope="col">Valid until</th>
                <th scope="col">State</th>
              </tr>
            </thead>
            <tbody>
              {rows.map((r) => (
                <tr key={r.key} className={r.key === chosen ? 'selected' : undefined}>
                  <th scope="row">
                    {r.certificate === null ? <span className="settings-refused">{r.error}</span> : (
                      <button type="button" className="settings-certificate-pick" aria-pressed={r.key === chosen}
                        onClick={() => { setChosen(r.key === chosen ? null : r.key); }}>
                        {commonName(r.certificate.subject)}
                      </button>
                    )}
                  </th>
                  <td>{r.where}</td>
                  <td>{r.place}</td>
                  <td>{r.certificate === null ? '' : day(r.certificate.notAfterMillis)}</td>
                  <td>{r.certificate === null ? <Chip tone="error" label="cannot be read" /> : STATE_CHIP[r.certificate.state]}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {shown?.certificate != null && (
        <Details row={shown} certificate={shown.certificate}
          onReplace={importing === null ? () => { setImporting(presetOf(shown)); } : null} />
      )}
      {importing !== null && (
        <CertificateImportForm key={`${importing.kind}/${importing.name}`} api={api} preset={importing}
          onClose={() => { setImporting(null); }} onImported={() => { setRound((r) => r + 1); }} />
      )}
      {answer !== null && <p className="muted">Read {time(answer.atMillis)}.</p>}
      <div className="settings-inline">
        <Button disabled={busy} onClick={() => { setRound((r) => r + 1); }}>Read again</Button>
        <Button disabled={importing !== null} onClick={() => { setImporting({ kind: 'tls', name: '' }); }}>Import…</Button>
      </div>
    </section>
  );
}

/** Replace… on a row: the HTTPS certificate, or the credential of its name. */
const presetOf = (row: CertificateRow): ImportPreset => (row.key.startsWith('https') ? { kind: 'https', name: '' } : { kind: 'tls', name: row.where });

function Details({ row, certificate: c, onReplace }: {
  readonly row: CertificateRow; readonly certificate: CertificateDetails; readonly onReplace: (() => void) | null;
}) {
  return (
    <article className="settings-card settings-certificate-details" aria-labelledby="settings-certificate-chosen">
      <h3 id="settings-certificate-chosen">{commonName(c.subject)}</h3>
      <dl>
        <dt>Subject</dt><dd>{c.subject}</dd>
        <dt>Issuer</dt><dd>{c.issuer}{c.issuer === c.subject ? ' (self-signed)' : ''}</dd>
        <dt>Serial number</dt><dd><code>{c.serial}</code></dd>
        <dt>Valid from</dt><dd>{time(c.notBeforeMillis)}</dd>
        <dt>Valid until</dt><dd>{time(c.notAfterMillis)} {STATE_CHIP[c.state]}</dd>
        <dt>Host names</dt><dd>{list(c.hostNames)}</dd>
        <dt>Key usage</dt><dd>{list(c.keyUsage)}</dd>
        <dt>Extended key usage</dt><dd>{list(c.extendedKeyUsage)}</dd>
        <dt>Certificate authority</dt><dd>{c.ca ? 'yes' : 'no'}</dd>
        <dt>Signature algorithm</dt><dd>{c.signatureAlgorithm}</dd>
        <dt>Key</dt><dd>{c.keySize > 0 ? `${c.keyType}, ${String(c.keySize)} bits` : c.keyType}</dd>
        <dt>SHA-256 fingerprint</dt><dd><code className="settings-certificate-fingerprint">{c.sha256}</code></dd>
        <dt>Place</dt><dd>{`${row.place}, ${row.where}`}</dd>
        <dt>Used by</dt>
        <dd>
          {row.usedBy.length === 0 ? <span className="muted">no link names this credential</span> : (
            <ul>{row.usedBy.map((u) => <li key={u}>{u}</li>)}</ul>
          )}
        </dd>
      </dl>
      {onReplace !== null && (
        <div className="settings-inline"><Button onClick={onReplace}>Replace…</Button></div>
      )}
    </article>
  );
}
