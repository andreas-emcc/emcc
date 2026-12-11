/**
 * C11 (CR-0064): the certificate import in Settings › Certificates. A TLS credential by name (its trust store, and
 * optionally its client certificate and key) or the HTTPS certificate. Check, then Import (owner, in the CDA's session):
 * Check sends the files and passwords and the server opens them, writing nothing; it answers the certificates, its
 * warnings and what to confirm. Import sends them again and writes. Any change after a check asks for a new check.
 * The passwords live only in this form's fields and go only in the requests' bodies; closing the form clears them.
 */
import { Button, Checkbox, Notice, Select, TextField } from '@emc2/plugin-sdk';
import { useId, useState, type ReactNode } from 'react';
import type { SettingsApi } from './api.ts';
import { commonName, type ImportAnswer, type ImportPart, type ImportRequest } from './certificates.ts';

/** CR-0064 point 5: at most 1 MiB a file. */
const MAX_FILE = 1024 * 1024;
const NAME = /^[a-z0-9-]{1,64}$/;

type Kind = 'tls' | 'https';
type StoreFormat = 'pkcs12' | 'jks' | 'pem';
type IdentityFormat = 'none' | StoreFormat;

const day = (ms: number) => new Date(ms).toISOString().slice(0, 10);

const APPLIES: Record<ImportAnswer['applies'], string> = {
  'new-handshakes': 'Links use it from their next connection; links connected now keep the old one until they reconnect.',
  'new-connections': 'New connections get the new certificate now.',
  'next-start': 'It applies at the next start of emcc.',
};

/** What the form opens with: a kind, and a credential's name to replace. */
export interface ImportPreset {
  readonly kind: Kind;
  readonly name: string;
}

export function CertificateImportForm({ api, preset, onClose, onImported }: {
  readonly api: SettingsApi;
  readonly preset: ImportPreset;
  readonly onClose: () => void;
  readonly onImported: () => void;
}) {
  const [kind, setKind] = useState<Kind>(preset.kind);
  const [name, setName] = useState(preset.name);
  const [trustFormat, setTrustFormat] = useState<StoreFormat>('pkcs12');
  const [trustFile, setTrustFile] = useState<File | null>(null);
  const [trustPassword, setTrustPassword] = useState('');
  const [idFormat, setIdFormat] = useState<IdentityFormat>(preset.kind === 'https' ? 'pkcs12' : 'none');
  const [idFile, setIdFile] = useState<File | null>(null);
  const [keyFile, setKeyFile] = useState<File | null>(null);
  const [idPassword, setIdPassword] = useState('');
  const [alias, setAlias] = useState('');
  const [checked, setChecked] = useState<ImportAnswer | null>(null);
  const [soonOk, setSoonOk] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [done, setDone] = useState<ImportAnswer | null>(null);

  /** Every change voids the last check. */
  const changed = <T,>(set: (v: T) => void) => (v: T) => {
    set(v);
    setChecked(null);
    setSoonOk(false);
    setMessage(null);
  };

  const tls = kind === 'tls';
  const nameError = tls && name !== '' && !NAME.test(name) ? '1 to 64 lower-case letters, digits and hyphens' : undefined;
  const missing = (tls && (!NAME.test(name) || trustFile === null || (trustFormat !== 'pem' && trustPassword === '')))
    || (idFormat !== 'none' && (idFile === null || (idFormat === 'pem' ? keyFile === null : idPassword === '')))
    || (!tls && idFormat === 'none');

  async function request(confirmed: boolean): Promise<ImportRequest | string> {
    const files = [trustFile, idFile, keyFile].filter((f): f is File => f !== null);
    const large = files.find((f) => f.size > MAX_FILE);
    if (large !== undefined) return `${large.name} is larger than 1 MiB.`;
    let trust: ImportPart | undefined;
    if (tls && trustFile !== null) {
      trust = { format: trustFormat, file: await base64(trustFile), ...(trustFormat === 'pem' ? {} : { password: trustPassword }) };
    }
    let identity: ImportPart | undefined;
    if (idFormat !== 'none' && idFile !== null) {
      identity = idFormat === 'pem'
        ? { format: 'pem', file: await base64(idFile), ...(keyFile === null ? {} : { privateKey: await base64(keyFile) }),
          ...(idPassword === '' ? {} : { password: idPassword }) }
        : { format: idFormat, file: await base64(idFile), password: idPassword, ...(alias.trim() === '' ? {} : { alias: alias.trim() }) };
    }
    return {
      kind, ...(tls ? { name } : {}), ...(trust === undefined ? {} : { trust }), ...(identity === undefined ? {} : { identity }),
      ...(confirmed ? { replace: checked?.confirm.includes('replace') === true, confirmSoon: soonOk } : {}),
    };
  }

  async function check() {
    setBusy(true);
    setMessage(null);
    const body = await request(false);
    const answer = typeof body === 'string' ? null : await api.checkCertificate(body);
    setBusy(false);
    if (typeof body === 'string') setMessage(body);
    else if (answer !== null && answer.ok) setChecked(answer.value);
    else if (answer !== null) setMessage(answer.message);
  }

  async function importNow() {
    setBusy(true);
    setMessage(null);
    const body = await request(true);
    const answer = typeof body === 'string' ? null : await api.importCertificate(body);
    setBusy(false);
    if (typeof body === 'string') setMessage(body);
    else if (answer !== null && answer.ok) {
      setDone(answer.value);
      setTrustPassword('');
      setIdPassword('');
      onImported();
    } else if (answer !== null) setMessage(answer.message);
  }

  if (done !== null) {
    return (
      <article className="settings-card settings-certificate-import" aria-labelledby="settings-certificate-import">
        <h3 id="settings-certificate-import">{done.kind === 'tls' ? `TLS credential ${done.name ?? ''}` : 'HTTPS certificate'}</h3>
        <Notice severity="info">
          {done.replaces ? 'Replaced' : 'Imported'}. {APPLIES[done.applies]}
          {done.httpsAddress !== null && ` Users then open ${done.httpsAddress}`}
        </Notice>
        <div className="settings-inline"><Button onClick={onClose}>Close</Button></div>
      </article>
    );
  }

  const replaces = checked?.confirm.includes('replace') === true;
  const soon = checked?.confirm.includes('expires-soon') === true;
  const soonUntil = checked !== null && soon ? checked.identity[0]?.notAfterMillis : undefined;
  return (
    <article className="settings-card settings-certificate-import" aria-labelledby="settings-certificate-import">
      <h3 id="settings-certificate-import">Import a certificate</h3>
      <p className="muted">
        The files and passwords go to the server, which keeps them in settings/credentials/. Check opens them there and writes nothing.
      </p>
      <Select<Kind> label="What" value={kind} disabled={busy} onChange={changed((k: Kind) => {
        setKind(k);
        if (k === 'https' && idFormat === 'none') setIdFormat('pkcs12');
      })} options={[{ value: 'tls', label: 'A TLS credential, for links' }, { value: 'https', label: 'The HTTPS certificate of this server' }]} />
      {tls && (
        <>
          <TextField label="Name" value={name} onChange={changed(setName)} disabled={busy} {...(nameError === undefined ? {} : { error: nameError })} spellCheck={false} autoComplete="off" />
          <fieldset className="settings-certificate-store">
            <legend>Trust store: the CA certificates of the peers</legend>
            <Select<StoreFormat> label="Trust store format" value={trustFormat} disabled={busy} onChange={changed(setTrustFormat)} options={[
              { value: 'pkcs12', label: 'PKCS #12 (.p12, .pfx)' }, { value: 'jks', label: 'JKS (.jks)' }, { value: 'pem', label: 'PEM CA certificates' }]} />
            <FileField label={trustFormat === 'pem' ? 'CA certificates' : 'Trust store'} disabled={busy} onChange={changed(setTrustFile)} />
            {trustFormat !== 'pem' && <PasswordField label="Trust store password" value={trustPassword} disabled={busy} onChange={changed(setTrustPassword)} />}
          </fieldset>
        </>
      )}
      <fieldset className="settings-certificate-store">
        <legend>{tls ? 'Client certificate and key, where the peer asks for one' : 'Server certificate and key'}</legend>
        <Select<IdentityFormat> label="Certificate and key format" value={idFormat} disabled={busy} onChange={changed(setIdFormat)} options={[
          ...(tls ? [{ value: 'none' as const, label: 'None' }] : []),
          { value: 'pkcs12', label: 'PKCS #12 key store (.p12, .pfx)' }, { value: 'jks', label: 'JKS key store (.jks)' },
          { value: 'pem', label: 'PEM certificate chain and private key' }]} />
        {idFormat === 'pem' && (
          <>
            <FileField label="Certificate chain, own certificate first" disabled={busy} onChange={changed(setIdFile)} />
            <FileField label="Private key" disabled={busy} onChange={changed(setKeyFile)} />
            <PasswordField label="Key password, if the key is encrypted" value={idPassword} disabled={busy} onChange={changed(setIdPassword)} />
          </>
        )}
        {(idFormat === 'pkcs12' || idFormat === 'jks') && (
          <>
            <FileField label="Key store" disabled={busy} onChange={changed(setIdFile)} />
            <PasswordField label="Key store password" value={idPassword} disabled={busy} onChange={changed(setIdPassword)} />
            <TextField label="Alias, where the store holds several keys" value={alias} onChange={changed(setAlias)} disabled={busy}
              spellCheck={false} autoComplete="off" />
          </>
        )}
      </fieldset>
      {message !== null && <Notice severity="error">{message}</Notice>}
      {checked !== null && <Checked answer={checked} />}
      {soonUntil !== undefined && (
        <Checkbox label={`Import it although it expires on ${day(soonUntil)}`} checked={soonOk} onChange={setSoonOk} disabled={busy} />
      )}
      <div className="settings-inline">
        <Button onClick={() => { void check(); }} disabled={busy || missing}>Check</Button>
        <Button variant={replaces ? 'danger' : 'primary'} onClick={() => { void importNow(); }}
          disabled={busy || checked === null || (soon && !soonOk)}>
          {replaces ? 'Replace' : 'Import'}
        </Button>
        <Button onClick={onClose} disabled={busy}>Cancel</Button>
      </div>
    </article>
  );
}

/** What the check found. */
function Checked({ answer }: { readonly answer: ImportAnswer }): ReactNode {
  const own = answer.identity[0];
  return (
    <div className="settings-certificate-checked" role="status">
      <dl>
        {own !== undefined && (
          <>
            <dt>Certificate</dt><dd>{commonName(own.subject)} ({own.subject})</dd>
            <dt>Issuer</dt><dd>{own.issuer}</dd>
            <dt>Valid until</dt><dd>{day(own.notAfterMillis)}</dd>
            <dt>Host names</dt><dd>{own.hostNames.length === 0 ? 'none' : own.hostNames.join(', ')}</dd>
            <dt>Chain</dt><dd>{answer.identity.length} certificates</dd>
          </>
        )}
        {answer.kind === 'tls' && <><dt>Trusted CAs</dt><dd>{answer.trusted.map((t) => commonName(t.subject)).join(', ')}</dd></>}
        <dt>Applies</dt><dd>{APPLIES[answer.applies]}</dd>
      </dl>
      {answer.confirm.includes('replace') && (
        <Notice severity="warning">
          {answer.kind === 'tls' ? `The TLS credential ${answer.name ?? ''} exists.` : 'The server has an HTTPS certificate.'} Replace
          keeps the old files once, as .previous, in settings/credentials/.
        </Notice>
      )}
      {answer.warnings.map((w) => <Notice key={w} severity="warning">{w}</Notice>)}
    </div>
  );
}

function FileField({ label, disabled, onChange }: { readonly label: string; readonly disabled: boolean; readonly onChange: (f: File | null) => void }) {
  const id = useId();
  return (
    <div className="emc2-field">
      <label className="emc2-field-label" htmlFor={id}>{label}</label>
      <input id={id} type="file" disabled={disabled} onChange={(e) => { onChange(e.currentTarget.files?.[0] ?? null); }} />
    </div>
  );
}

function PasswordField({ label, value, disabled, onChange }: {
  readonly label: string; readonly value: string; readonly disabled: boolean; readonly onChange: (v: string) => void;
}) {
  const id = useId();
  return (
    <div className="emc2-field">
      <label className="emc2-field-label" htmlFor={id}>{label}</label>
      <input id={id} className="emc2-input" type="password" autoComplete="new-password" value={value} disabled={disabled}
        onChange={(e) => { onChange(e.currentTarget.value); }} />
    </div>
  );
}

async function base64(file: File): Promise<string> {
  const bytes = new Uint8Array(await file.arrayBuffer());
  let binary = '';
  for (let i = 0; i < bytes.length; i += 0x8000) {
    binary += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  }
  return btoa(binary);
}
