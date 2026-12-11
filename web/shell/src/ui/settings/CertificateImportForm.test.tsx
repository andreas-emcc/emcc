import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settingsServices } from '../../testing/fakes.ts';
import { CertificateImportForm, type ImportPreset } from './CertificateImportForm.tsx';
import { CertificatesEntry } from './CertificatesEntry.tsx';
import type { CertificateDetails, ImportAnswer, InstalledCertificates } from './certificates.ts';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const SECRET = 'test-only-pass';

const CLIENT: CertificateDetails = {
  subject: 'CN=emcc-client', issuer: 'CN=emcc test CA', serial: '1A', notBeforeMillis: Date.UTC(2026, 0, 1),
  notAfterMillis: Date.UTC(2026, 11, 20), state: 'soon', hostNames: [], keyUsage: [], extendedKeyUsage: [], ca: false,
  signatureAlgorithm: 'SHA256withECDSA', keyType: 'EC', keySize: 256, sha256: 'AB',
};
const CA: CertificateDetails = { ...CLIENT, subject: 'CN=emcc test CA', state: 'valid', ca: true };

const CHECKED: ImportAnswer = {
  written: false, kind: 'tls', name: 'north', replaces: true, identity: [CLIENT, CA], trusted: [CA],
  warnings: ['The certificate expires on 2026-12-20, within 30 days.', 'Links already connected keep the old credential until they reconnect.'],
  confirm: ['replace', 'expires-soon'], applies: 'new-handshakes', httpsAddress: null,
};

function json(body: unknown, status = 200) {
  return Promise.resolve(new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } }));
}

function form(doFetch: typeof fetch, preset: ImportPreset = { kind: 'tls', name: '' }) {
  const onImported = vi.fn();
  const onClose = vi.fn();
  render(<CertificateImportForm api={settingsServices(doFetch).api} preset={preset} onClose={onClose} onImported={onImported} />);
  return { onImported, onClose };
}

function choose(label: string, name: string, bytes = [1, 2, 3]) {
  fireEvent.change(screen.getByLabelText(label), { target: { files: [new File([new Uint8Array(bytes)], name)] } });
}

const type = (label: string, value: string) => { fireEvent.change(screen.getByLabelText(label), { target: { value } }); };

function fillTls() {
  type('Name', 'north');
  choose('Trust store', 'trust.p12');
  type('Trust store password', SECRET);
  fireEvent.change(screen.getByLabelText('Certificate and key format'), { target: { value: 'pkcs12' } });
  choose('Key store', 'client.p12', [4, 5]);
  type('Key store password', SECRET);
}

const bodyOf = (call: Parameters<typeof fetch> | undefined): Record<string, unknown> =>
  JSON.parse(typeof call?.[1]?.body === 'string' ? call[1].body : '{}') as Record<string, unknown>;

describe('Settings › Certificates › Import (C11, CR-0064)', () => {
  it('checks first, shows what it found and what to confirm, then replaces with the confirmations', async () => {
    const doFetch = vi.fn<typeof fetch>((path) => json(typeof path === 'string' && path.endsWith('/check') ? CHECKED : { ...CHECKED, written: true, confirm: [] }));
    const { onImported } = form(doFetch);
    expect(screen.getByRole('button', { name: 'Import' }).hasAttribute('disabled')).toBe(true);
    fillTls();
    fireEvent.click(screen.getByRole('button', { name: 'Check' }));

    await screen.findByText('Links already connected keep the old credential until they reconnect.');
    expect(doFetch.mock.calls[0]?.[0]).toBe('/api/settings/certificates/check');
    const sent = bodyOf(doFetch.mock.calls[0]);
    expect(sent).toEqual({
      kind: 'tls', name: 'north', trust: { format: 'pkcs12', file: 'AQID', password: SECRET },
      identity: { format: 'pkcs12', file: 'BAU=', password: SECRET },
    });
    expect(screen.getByText('emcc-client (CN=emcc-client)')).toBeTruthy();
    const replace = screen.getByRole('button', { name: 'Replace' });
    expect(replace.hasAttribute('disabled')).toBe(true);
    fireEvent.click(screen.getByLabelText('Import it although it expires on 2026-12-20'));
    fireEvent.click(replace);

    await screen.findByText(/^Replaced\. Links use it from their next connection/);
    expect(doFetch.mock.calls[1]?.[0]).toBe('/api/settings/certificates/import');
    expect(bodyOf(doFetch.mock.calls[1])).toMatchObject({ replace: true, confirmSoon: true });
    expect(onImported).toHaveBeenCalledTimes(1);
    expect(document.body.textContent).not.toContain(SECRET);
  });

  it('asks for a new check after any change, and shows the server\'s reason for a refusal', async () => {
    const doFetch = vi.fn<typeof fetch>()
      .mockImplementationOnce(() => json({ ...CHECKED, confirm: [], warnings: [] }))
      .mockImplementationOnce(() => json({ problems: [{ path: '', problem: 'the trust store cannot be read: the password is wrong' }] }, 400));
    form(doFetch);
    fillTls();
    fireEvent.click(screen.getByRole('button', { name: 'Check' }));
    await waitFor(() => { expect(screen.getByRole('button', { name: 'Import' }).hasAttribute('disabled')).toBe(false); });
    type('Trust store password', 'another');
    expect(screen.getByRole('button', { name: 'Import' }).hasAttribute('disabled')).toBe(true);

    fireEvent.click(screen.getByRole('button', { name: 'Check' }));
    expect((await screen.findByRole('alert')).textContent).toBe('Not imported: the trust store cannot be read: the password is wrong.');
  });

  it('imports the HTTPS certificate, which always has a key, and says where users find emcc after the next start', async () => {
    const answer: ImportAnswer = { ...CHECKED, kind: 'https', name: null, replaces: false, trusted: [], confirm: [], warnings: [],
      applies: 'next-start', httpsAddress: 'https://emcc.test:8080/' };
    const doFetch = vi.fn<typeof fetch>((path) => json(typeof path === 'string' && path.endsWith('/check') ? answer : { ...answer, written: true }));
    form(doFetch, { kind: 'https', name: '' });
    const format = screen.getByLabelText('Certificate and key format');
    expect(within(format).queryByRole('option', { name: 'None' })).toBeNull();
    fireEvent.change(format, { target: { value: 'pem' } });
    choose('Certificate chain, own certificate first', 'chain.pem');
    choose('Private key', 'key.pem', [9]);
    fireEvent.click(screen.getByRole('button', { name: 'Check' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Import' }));
    expect((await screen.findByText(/^Imported\./)).textContent).toBe('Imported. It applies at the next start of emcc. Users then open'
      + ' https://emcc.test:8080/');
    expect(bodyOf(doFetch.mock.calls[0])).toEqual({ kind: 'https', identity: { format: 'pem', file: 'AQID', privateKey: 'CQ==' } });
  });

  it('opens from a credential\'s details with its name, to replace it', async () => {
    const installed: InstalledCertificates = { atMillis: 0, https: null, credentials: [{ name: 'north', setting: 'emc2.tls.north', error: null,
      identity: [CLIENT], trusted: [CA], usedBy: [{ pluginId: 'cot', plugin: 'CoT', at: '/links/0/tlsCredential', item: 'north', implicit: true }] }] };
    render(<CertificatesEntry api={settingsServices(vi.fn<typeof fetch>(() => json(installed))).api} />);
    fireEvent.click(await screen.findByRole('button', { name: 'emcc-client' }));
    expect(screen.getByText('CoT: north (/links/0/tlsCredential, empty: the link\'s name)')).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Replace…' }));
    expect(screen.getByLabelText<HTMLInputElement>('Name').value).toBe('north');
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByLabelText('Name')).toBeNull();
  });
});
