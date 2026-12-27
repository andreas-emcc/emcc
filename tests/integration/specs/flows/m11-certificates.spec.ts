// Quick run: @settings @tak @plugin-cot
// Quick run of this file alone: node tests/integration/run.mjs --skip-build -- specs/flows/m11-certificates.spec.ts
import { expect, test, type Page } from '@playwright/test';
import { X509Certificate } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync } from 'node:fs';
import { request as httpRequest } from 'node:http';
import { networkInterfaces } from 'node:os';
import { join } from 'node:path';
import { connect, type PeerCertificate } from 'node:tls';
import { linkStatus, setLinks } from '../../lib/cot';
import { stopOwnServer, withOwnServers, type OwnServer } from '../../lib/own-server';
import { installPlugins } from '../../lib/plugins.mjs';
import { emccFolderOf } from '../../lib/server.mjs';
import { startTakDouble } from '../../lib/tak-double.mjs';
import { serverCertificate, TEST_CA_FOLDER, TEST_CA_PEM, testCaMissing, writeHttpsSettings } from '../../lib/test-ca.mjs';
import { makeTestCertificates } from '../../lib/test-certs.mjs';

// Certificates in Settings (M11 T1; C10 the panel, C11 the import, CR-0064 with owner AQV "Check, then Import"),
// each on a server of its own, as an admin of a standalone server (the dev profile):
//   1. A TLS credential for a cot TLS link to the TAK test double (certificates made at test time): before it, the
//      link cannot connect; imported in Settings › Certificates (Import…, Check, Import), first with a wrong trust
//      store password, which is refused and writes nothing, then right; the link connects with it without a restart;
//      the panel lists the client certificate and the trusted CA for the credential; the log names the import.
//   2. The HTTPS certificate renewed: a server on the ESA's test CA's emcc-server gets one the test makes through
//      POST /api/settings/certificates/import (Replace and the 30-day warning confirmed, after the 409s that ask for
//      them); a new TLS connection gets the new certificate at once; the old properties file is kept as .previous.
//   3. An import over plain HTTP from another computer: a server listening on all addresses, called at this
//      computer's LAN address (so not from loopback), refuses check and import with 403 and the transport's reason,
//      and writes nothing; the same request on 127.0.0.1 gets past that rule.
// Passwords are never printed: the files and passwords are made in the test's output folder.

test.describe.configure({ timeout: 240_000 });

const CHECK = '/api/settings/certificates/check';
const IMPORT = '/api/settings/certificates/import';

type Problem = { problems: { path: string; problem: string }[] };

function b64(file: string): string {
  return readFileSync(file).toString('base64');
}

/** POSTs JSON with Node's http (no Origin, as a script would), to any address; resolves with status and body. */
function postJson(url: string, body: unknown): Promise<{ status: number; json: any }> {
  return new Promise((resolve, reject) => {
    const data = Buffer.from(JSON.stringify(body));
    const req = httpRequest(url, { method: 'POST', headers: { 'Content-Type': 'application/json', 'Content-Length': data.length } }, (res) => {
      const chunks: Buffer[] = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => {
        const text = Buffer.concat(chunks).toString('utf8');
        let json: unknown = text;
        try { json = text === '' ? null : JSON.parse(text); } catch { /* not JSON */ }
        resolve({ status: res.statusCode ?? 0, json });
      });
    });
    req.setTimeout(20_000, () => req.destroy(new Error('no answer within 20 s')));
    req.once('error', reject);
    req.end(data);
  });
}

/** The files in the emcc folder's settings/credentials/ (none if it is not there). */
function credentialFiles(server: OwnServer): string[] {
  const folder = join(server.emccFolder, 'settings', 'credentials');
  // Under run.mjs --picture-store postgresql the runner puts the store's own password file here (T2): not the import's.
  return existsSync(folder) ? readdirSync(folder).filter((f) => f !== 'postgresql.properties').sort() : [];
}

/** Settings › Certificates in a browser. */
async function openCertificates(page: Page, server: OwnServer) {
  await page.goto(`${server.baseUrl}/#settings/certificates`);
  const panel = page.getByRole('region', { name: 'Certificates', exact: true });
  await expect(panel.getByRole('heading', { name: 'Certificates', exact: true })).toBeVisible();
  return panel;
}

/** The panel's table as rows of its five columns' text. */
async function tableRows(page: Page): Promise<string[][]> {
  return page.getByRole('table', { name: 'Installed certificates' }).locator('tbody tr').evaluateAll((rows) =>
    rows.map((r) => Array.from(r.querySelectorAll('th, td')).map((c) => (c.textContent ?? '').replace(/\s+/g, ' ').trim())));
}

test('a TLS credential imported in Settings › Certificates (C10, C11; CR-0064, AQV): a wrong trust store password is refused at Check and writes nothing; the right one is checked and imported; a cot TLS link that names it connects to the TAK double without a restart; the panel lists its client certificate and trusted CA; the log names the import', async ({ page }, testInfo) => {
  const certs = makeTestCertificates(testInfo.outputPath('certs'), { clientName: 'emc2-ita-import' });
  const double = await startTakDouble({ certs });
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      installPlugins(folders.pluginsDir, { only: ['cot'] });
      mkdirSync(join(emccFolderOf(folders.dataDir), 'settings', 'credentials'), { recursive: true }); // as a release ships it
      const server = await start();

      // The link names a credential that is not there yet: it does not connect.
      await setLinks(server, [{ name: 'ita-tak', direction: 'in', transport: 'tls', port: double.port, tlsCredential: 'ita-tak', refreshSeconds: 0 } as never]);
      // Not a fixed wait (TEST-5): the link has tried and says why it failed, and then has not connected.
      await expect.poll(() => linkStatus(server, 'ita-tak'), { timeout: 30_000, message: 'the link fails on the missing credential' }).toMatch(/credential 'ita-tak' is missing/);
      expect(double.connections.length, 'no connection without the credential').toBe(0);
      testInfo.annotations.push({ type: 'the link before the import', description: await linkStatus(server, 'ita-tak') });

      const panel = await openCertificates(page, server);
      await expect(panel, 'no certificates yet').toContainText('No certificates: the server runs over plain HTTP and has no TLS credentials.');
      await panel.getByRole('button', { name: 'Import…', exact: true }).click();
      const form = page.getByRole('article', { name: 'Import a certificate' });
      await expect(form).toBeVisible();
      await form.getByLabel('What').selectOption({ label: 'A TLS credential, for links' });
      await form.getByLabel('Name', { exact: true }).fill('ita-tak');
      await form.getByLabel('Trust store format').selectOption({ label: 'PKCS #12 (.p12, .pfx)' });
      await form.getByLabel('Trust store', { exact: true }).setInputFiles(certs.trustStore);
      await form.getByLabel('Certificate and key format').selectOption({ label: 'PKCS #12 key store (.p12, .pfx)' });
      await form.getByLabel('Key store', { exact: true }).setInputFiles(certs.client);
      await form.getByLabel('Key store password').fill(certs.password);

      // A wrong trust store password: refused at Check, nothing written.
      await form.getByLabel('Trust store password').fill(`${certs.password}-wrong`);
      await form.getByRole('button', { name: 'Check', exact: true }).click();
      await expect(form, 'the refusal').toContainText('the trust store cannot be read: the password is wrong');
      expect(credentialFiles(server), 'nothing written for a wrong password').toEqual([]);
      const refused = await postJson(`${server.baseUrl}${IMPORT}`, {
        kind: 'tls', name: 'ita-tak',
        trust: { format: 'pkcs12', file: b64(certs.trustStore), password: `${certs.password}-wrong` },
        identity: { format: 'pkcs12', file: b64(certs.client), password: certs.password },
      });
      expect(refused.status, 'the import endpoint refuses it too').toBe(400);
      expect((refused.json as Problem).problems.map((p) => p.problem), 'with the reason').toContainEqual(expect.stringContaining('the trust store cannot be read: the password is wrong'));
      expect(credentialFiles(server), 'still nothing written').toEqual([]);

      // The right password: Check shows the client certificate, Import writes and applies.
      await form.getByLabel('Trust store password').fill(certs.password);
      await form.getByRole('button', { name: 'Check', exact: true }).click();
      const checked = form.locator('.settings-certificate-checked');
      await expect(checked, 'the check names the client certificate').toContainText('emc2-ita-import');
      testInfo.annotations.push({ type: 'the check', description: (await checked.innerText()).replace(/\s+/g, ' ').trim() });
      expect(credentialFiles(server), 'Check writes nothing').toEqual([]);
      // The test's certificates are valid for 2 days: Import waits for the 30-day warning to be confirmed.
      const soon = form.getByRole('checkbox', { name: /^Import it although it expires on \d{4}-\d{2}-\d{2}$/ });
      await expect(form.getByRole('button', { name: 'Import', exact: true }), 'Import greyed until the warning is confirmed').toBeDisabled();
      await soon.check();
      await form.getByRole('button', { name: 'Import', exact: true }).click();
      await expect(panel.getByRole('status').filter({ hasText: /^Imported\./ }), 'imported, for new handshakes').toContainText('Imported. Links use it from their next connection');
      const written = credentialFiles(server);
      testInfo.annotations.push({ type: 'settings/credentials/', description: written.join(', ') });
      expect(written, 'the properties file and the two stores').toEqual(expect.arrayContaining([
        'tls-ita-tak.properties', expect.stringMatching(/^tls-ita-tak-trust-\d{8}T\d{6}Z\.p12$/), expect.stringMatching(/^tls-ita-tak-key-\d{8}T\d{6}Z\.p12$/)]));
      await panel.getByRole('button', { name: 'Close', exact: true }).click();

      // The link connects with it, without a restart.
      const connection = await double.waitForConnections(1, 90_000);
      expect(connection, 'authorized with the imported client certificate').toMatchObject({ authorized: true, peer: 'emc2-ita-import' });
      await expect.poll(() => linkStatus(server, 'ita-tak'), { message: 'the link is up', timeout: 30_000 }).not.toMatch(/down|fail|error/i);

      // The panel and its endpoint list them.
      await expect.poll(() => tableRows(page), { message: 'the panel lists the client certificate and the CA', timeout: 10_000 }).toEqual(expect.arrayContaining([
        expect.arrayContaining(['emc2-ita-import', expect.stringContaining('ita-tak'), 'Client certificate']),
        expect.arrayContaining(['emc2 ITA test CA', expect.stringContaining('ita-tak'), 'Trusted CA']),
      ]));
      testInfo.annotations.push({ type: 'the panel', description: JSON.stringify(await tableRows(page)) });
      const listed = await (await fetch(`${server.baseUrl}/api/settings/certificates`)).json();
      const credential = listed.credentials.find((c: { name: string }) => c.name === 'ita-tak');
      expect(credential, 'GET /api/settings/certificates').toBeDefined();
      expect(credential.identity[0].subject, 'its identity').toContain('CN=emc2-ita-import');
      expect(credential.usedBy.map((u: { pluginId: string }) => u.pluginId), 'used by cot').toContain('cot');
      expect(JSON.stringify(listed), 'no password in the list').not.toContain(certs.password);

      const log = readFileSync(server.logFile, 'utf8');
      expect(log, 'the import\'s log line').toMatch(/Certificate import by .*: TLS credential ita-tak, new; identity .*CN=emc2-ita-import/);
      expect(log, 'no password in the log').not.toContain(certs.password);
      await stopOwnServer(server, { expectedLog: [/Certificate import by .*refused: .*the password is wrong/] });
    });
  } finally {
    await double.close();
  }
});

/** A new TLS connection's certificate (no session reuse), trusting only `ca` (a PEM file). */
function handshake(port: number, ca: string): Promise<PeerCertificate> {
  return new Promise((resolve, reject) => {
    const socket = connect({ host: '127.0.0.1', port, servername: 'localhost', ca: readFileSync(ca) }, () => {
      const certificate = socket.getPeerCertificate();
      socket.end();
      resolve(certificate);
    });
    socket.setTimeout(10_000, () => socket.destroy(new Error('no TLS handshake within 10 s')));
    socket.once('error', reject);
  });
}

/** A PEM certificate's SHA-256 fingerprint, as Node's TLS gives it. */
function fingerprint(pemFile: string): string {
  return new X509Certificate(readFileSync(pemFile)).fingerprint256;
}

/** POSTs JSON over the server's HTTPS (trusted through run.mjs's NODE_EXTRA_CA_CERTS). */
async function postHttps(server: OwnServer, path: string, body: unknown): Promise<{ status: number; json: any }> {
  const response = await fetch(`${server.baseUrl}${path}`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  const text = await response.text();
  return { status: response.status, json: text === '' ? null : JSON.parse(text) };
}

test('the HTTPS certificate renewed through the import (C11; CR-0064): over HTTPS, Replace and the 30-day warning are asked for (409) and then confirmed; the answer says new connections get it now; a new TLS connection gets the new certificate without a restart; the old https.properties is kept as .previous', async ({}, testInfo) => {
  test.skip(testCaMissing() !== undefined, testCaMissing() ?? '');
  // The new certificate is one the test makes (for 127.0.0.1 and localhost, valid 2 days, so the 30-day warning
  // applies): the ESA's emcc-server-expiring expired on 2026-12-06 (reported to the ESA through the MCA).
  const certs = makeTestCertificates(testInfo.outputPath('certs'));
  await withOwnServers(testInfo, async (folders, start) => {
    writeHttpsSettings(emccFolderOf(folders.dataDir), 'emcc-server', 'pkcs12');
    const server = await start([], { https: true });
    const before = serverCertificate('emcc-server');
    const first = await handshake(server.port, TEST_CA_PEM);
    expect(first.fingerprint256, 'the old certificate first').toBe(fingerprint(join(TEST_CA_FOLDER, before.pem)));

    const body = { kind: 'https', identity: { format: 'pkcs12', file: b64(certs.server), password: certs.password, alias: 'server' } };
    const asked = await postHttps(server, CHECK, body);
    testInfo.annotations.push({ type: 'the check', description: JSON.stringify({ status: asked.status, confirm: asked.json?.confirm, applies: asked.json?.applies, warnings: asked.json?.warnings }) });
    expect(asked.status, `Check: ${JSON.stringify(asked.json)}`).toBe(200);
    expect(asked.json.confirm, 'Check asks for Replace and the 30-day warning').toEqual(expect.arrayContaining(['replace', 'expires-soon']));
    expect(asked.json.applies, 'for new connections').toBe('new-connections');
    const unconfirmed = await postHttps(server, IMPORT, body);
    expect(unconfirmed.status, `Import without the confirmations: ${JSON.stringify(unconfirmed.json)}`).toBe(409);
    const onlyReplace = await postHttps(server, IMPORT, { ...body, replace: true });
    expect(onlyReplace.status, 'Import without confirming the 30 days').toBe(409);
    expect((onlyReplace.json as Problem).problems.map((p) => p.problem), 'the 30 days').toContainEqual(expect.stringContaining('the certificate expires within 30 days: confirm it'));

    const done = await postHttps(server, IMPORT, { ...body, replace: true, confirmSoon: true });
    expect(done.status, `Import: ${JSON.stringify(done.json)}`).toBe(200);
    expect(done.json, 'replaced, for new connections').toMatchObject({ kind: 'https', replaces: true, applies: 'new-connections', confirm: [] });

    // A new connection: the new certificate, trusted through the test's own CA. (The test process trusts only the
    // ESA's CA for fetch, so the server is stopped without its stop endpoint.)
    const serverPem = join(certs.folder, 'server.pem');
    await expect.poll(async () => (await handshake(server.port, certs.caPem)).fingerprint256, { message: 'a new connection gets the new certificate', timeout: 10_000 })
      .toBe(fingerprint(serverPem));
    const files = credentialFiles(server);
    testInfo.annotations.push({ type: 'settings/credentials/', description: files.join(', ') });
    expect(files, 'the old settings kept').toContain('https.properties.previous');
    expect(readFileSync(server.logFile, 'utf8'), 'the log line').toMatch(/Certificate import by .*: the HTTPS certificate, replaced/);
  });
});

/** This computer's first non-internal IPv4 address, or undefined. */
function lanAddress(): string | undefined {
  return Object.values(networkInterfaces()).flat().find((a) => a !== undefined && a.family === 'IPv4' && !a.internal)?.address;
}

test('a certificate import over plain HTTP from another computer is refused (C11; CR-0064): called at this computer\'s LAN address, check and import answer 403 with the transport\'s reason and write nothing; on 127.0.0.1 the same request gets past that rule', async ({}, testInfo) => {
  const lan = lanAddress();
  test.skip(lan === undefined, 'this computer has no LAN address');
  const certs = makeTestCertificates(testInfo.outputPath('certs'));
  await withOwnServers(testInfo, async (folders, start) => {
    installPlugins(folders.pluginsDir, { only: ['cot'] });
    mkdirSync(join(emccFolderOf(folders.dataDir), 'settings', 'credentials'), { recursive: true }); // as a release ships it
    // A server without login listens on this computer only, unless an admin allows the network and names the host
    // the others use (server/README.md).
    const server = await start(['--emc2.login.no-login.allow-network=true', `--emc2.allowed-hosts=${lan}`], { address: '0.0.0.0' });
    const body = { kind: 'tls', name: 'ita-remote', trust: { format: 'pkcs12', file: b64(certs.trustStore), password: certs.password } };
    const reason = 'a certificate is imported over HTTPS only, or over plain HTTP from a browser on the server itself: this request came over plain HTTP from another computer';
    for (const path of [CHECK, IMPORT]) {
      const answer = await postJson(`http://${lan}:${server.port}${path}`, body);
      testInfo.annotations.push({ type: `${path} at the LAN address`, description: `${answer.status} ${JSON.stringify(answer.json)}` });
      expect(answer.status, `${path} from the LAN address: ${JSON.stringify(answer.json)}`).toBe(403);
      expect(answer.json, 'the reason').toMatchObject({ problems: expect.arrayContaining([expect.objectContaining({ problem: reason })]) });
    }
    expect(credentialFiles(server), 'nothing written').toEqual([]);

    const local = await postJson(`${server.baseUrl}${CHECK}`, body);
    expect(local.status, `on 127.0.0.1 the check passes: ${JSON.stringify(local.json)}`).toBe(200);
    expect(readFileSync(server.logFile, 'utf8'), 'the log names the refusal').toMatch(/Certificate import by .*: refused at .*plain HTTP from another computer/);
    await stopOwnServer(server, { expectedLog: [/Certificate import by .*refused at/] });
  });
});
