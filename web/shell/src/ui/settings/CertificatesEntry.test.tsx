import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settingsServices } from '../../testing/fakes.ts';
import { CertificatesEntry } from './CertificatesEntry.tsx';
import { commonName, type CertificateDetails, type InstalledCertificates } from './certificates.ts';
import { settingsEntries } from './entries.ts';

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const DAY = 86_400_000;

function certificate(subject: string, issuer: string, more: Partial<CertificateDetails> = {}): CertificateDetails {
  return {
    subject, issuer, serial: '1A2B', notBeforeMillis: Date.UTC(2026, 0, 1), notAfterMillis: Date.UTC(2027, 0, 1), state: 'valid',
    hostNames: [], keyUsage: [], extendedKeyUsage: [], ca: false, signatureAlgorithm: 'SHA256withRSA', keyType: 'RSA', keySize: 2048,
    sha256: 'AB:CD', ...more,
  };
}

const CA = certificate('CN=emcc test CA', 'CN=emcc test CA', { ca: true, keyUsage: ['keyCertSign', 'cRLSign'] });
const ANSWER: InstalledCertificates = {
  atMillis: Date.UTC(2026, 11, 8, 12, 30),
  https: { chain: [certificate('CN=localhost,O=emcc', 'CN=localhost,O=emcc', { state: 'soon', notAfterMillis: Date.UTC(2026, 11, 20),
    hostNames: ['DNS:localhost', 'IP:127.0.0.1'] })], error: null },
  credentials: [
    { name: 'broken', setting: 'emc2.tls.broken', error: 'emc2.tls.broken.trust-store cannot be read: the password is wrong', identity: [],
      trusted: [], usedBy: [] },
    { name: 'tak', setting: 'emc2.tls.tak', error: null,
      identity: [certificate('CN=emcc-client', 'CN=emcc test CA', { keyType: 'EC', keySize: 256, extendedKeyUsage: ['clientAuth'],
        notBeforeMillis: Date.UTC(2026, 11, 1) - DAY, sha256: '01:02:03' }), CA],
      trusted: [CA],
      usedBy: [{ pluginId: 'cot', plugin: 'CoT', at: '/links/0/credential', item: 'North' }] },
  ],
};

function show(answer: unknown = ANSWER, status = 200) {
  const doFetch = vi.fn<typeof fetch>(() => Promise.resolve(new Response(JSON.stringify(answer), {
    status, headers: { 'Content-Type': 'application/json' },
  })));
  render(<CertificatesEntry api={settingsServices(doFetch).api} />);
  return doFetch;
}

describe('Settings › Certificates (owner AQI, M11)', () => {
  it('is an entry of its own, after Export and import', () => {
    const own = settingsEntries([]).map((e) => e.label);
    expect(own.slice(own.indexOf('Export and import'))).toEqual(['Export and import', 'Certificates']);
  });

  it('lists every installed certificate: the HTTPS chain, each credential\'s client chain and trusted CAs, and one that cannot be read', async () => {
    const doFetch = show();
    const table = await screen.findByRole('table', { name: 'Installed certificates' });
    expect(doFetch.mock.calls[0]?.[0]).toBe('/api/settings/certificates');
    const rows = within(table).getAllByRole('row').slice(1).map((r) => [...r.querySelectorAll('th, td')].map((c) => c.textContent));
    expect(rows).toEqual([
      ['localhost', 'HTTPS server', 'Server certificate', '2026-12-20', 'expires soon'],
      ['emc2.tls.broken.trust-store cannot be read: the password is wrong', 'broken', 'Cannot be read', '', 'cannot be read'],
      ['emcc-client', 'tak', 'Client certificate', '2027-01-01', 'valid'],
      ['emcc test CA', 'tak', 'CA in the client chain (2 of 2)', '2027-01-01', 'valid'],
      ['emcc test CA', 'tak', 'Trusted CA', '2027-01-01', 'valid'],
    ]);
    expect(screen.getByText('Read 2026-12-08 12:30 UTC.')).toBeTruthy();
  });

  it('shows all of a chosen certificate\'s properties and the links that use its credential, never a path', async () => {
    show();
    fireEvent.click(await screen.findByRole('button', { name: 'emcc-client' }));
    const details = screen.getByRole('article', { name: 'emcc-client' });
    const terms = within(details).getAllByRole('term').map((t) => t.textContent);
    const values = within(details).getAllByRole('definition').map((d) => d.textContent);
    expect(Object.fromEntries(terms.map((t, i) => [t, values[i]]))).toEqual({
      Subject: 'CN=emcc-client',
      Issuer: 'CN=emcc test CA',
      'Serial number': '1A2B',
      'Valid from': '2026-11-30 00:00 UTC',
      'Valid until': '2027-01-01 00:00 UTC valid',
      'Host names': 'none',
      'Key usage': 'none',
      'Extended key usage': 'clientAuth',
      'Certificate authority': 'no',
      'Signature algorithm': 'SHA256withRSA',
      Key: 'EC, 256 bits',
      'SHA-256 fingerprint': '01:02:03',
      Place: 'Client certificate, tak',
      'Used by': 'CoT: North (/links/0/credential)',
    });
    expect(screen.getByRole('button', { name: 'emcc-client' }).getAttribute('aria-pressed')).toBe('true');

    fireEvent.click(screen.getByRole('button', { name: 'localhost' }));
    const https = screen.getByRole('article', { name: 'localhost' });
    expect(within(https).getByText('CN=localhost,O=emcc (self-signed)')).toBeTruthy();
    expect(within(https).getByText('DNS:localhost, IP:127.0.0.1')).toBeTruthy();
    expect(within(https).getByText('The server\'s HTTPS')).toBeTruthy();
  });

  it('says so when there is nothing installed, and reads again on request', async () => {
    const doFetch = show({ atMillis: 1, https: null, credentials: [] });
    expect(await screen.findByText('No certificates: the server runs over plain HTTP and has no TLS credentials.')).toBeTruthy();
    await waitFor(() => { expect(screen.getByRole<HTMLButtonElement>('button', { name: 'Read again' }).disabled).toBe(false); });
    fireEvent.click(screen.getByRole('button', { name: 'Read again' }));
    await waitFor(() => { expect(doFetch).toHaveBeenCalledTimes(2); });
  });

  it('shows why the server refused, and an answer it cannot read', async () => {
    show({}, 403);
    expect(await screen.findByRole('alert')).toBeTruthy();
    cleanup();
    show({ atMillis: 1, credentials: 'none', https: null });
    expect((await screen.findByRole('alert')).textContent).toContain('cannot read');
  });

  it('names a certificate by its common name, escapes undone', () => {
    expect(commonName('CN=emcc\\, test,O=x')).toBe('emcc, test');
    expect(commonName('O=no name')).toBe('O=no name');
    expect(commonName('O=x,CN=last')).toBe('last');
  });
});
