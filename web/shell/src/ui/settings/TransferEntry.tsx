/**
 * Settings › Export and import (ADR-0065, M10 C2; owner, in the CDA's session: an entry of its own, after Labeling, and
 * Import asks once). Export saves what an admin has set to a file; Import applies such a file and shows the server's
 * report: how many settings were applied, each one skipped and why, then the warnings. The server checks
 * `settings.admin` and every setting, as for a save.
 */
import { Button, ConfirmDialog, Notice } from '@emc2/plugin-sdk';
import { useRef, useState, useSyncExternalStore } from 'react';
import type { ViewServices } from '../services.ts';
import type { ImportReport, SkipReason } from './api.ts';

const REASON_TEXT: Readonly<Record<SkipReason, string>> = {
  'not-installed': 'not installed here',
  unknown: 'unknown to the installed version',
  invalid: 'not a valid value',
  refused: 'refused by the server',
};

/** "1 setting", "3 settings". */
const settings = (n: number) => `${String(n)} ${n === 1 ? 'setting' : 'settings'}`;

export function TransferEntry({ services, panelsUnsaved }: { readonly services: ViewServices; readonly panelsUnsaved: boolean }) {
  const drafts = services.drafts;
  const draftKeys = useSyncExternalStore(drafts.subscribe, () => drafts.keys());
  const picker = useRef<HTMLInputElement>(null);
  const [busy, setBusy] = useState(false);
  const [asking, setAsking] = useState<File | null>(null);
  const [message, setMessage] = useState<{ readonly ok: boolean; readonly text: string } | null>(null);
  const [report, setReport] = useState<ImportReport | null>(null);
  const unsaved = draftKeys.length > 0 || panelsUnsaved;

  const exportFile = async () => {
    setBusy(true);
    const answer = await services.api.exportSettings();
    setBusy(false);
    if (!answer.ok) {
      setMessage({ ok: false, text: answer.message });
      return;
    }
    const url = URL.createObjectURL(new Blob([answer.value.text], { type: 'application/json' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = answer.value.name;
    link.click();
    URL.revokeObjectURL(url);
    setMessage({ ok: true, text: `Exported to ${answer.value.name}.` });
  };

  const chooseFile = () => {
    setReport(null);
    if (unsaved) {
      setMessage({ ok: false, text: 'Save or discard the unsaved changes first.' });
      return;
    }
    setMessage(null);
    picker.current?.click();
  };

  const importFile = async (file: File) => {
    setAsking(null);
    setBusy(true);
    const answer = await services.api.importSettings(await file.text());
    setBusy(false);
    if (answer.ok) {
      setReport(answer.value);
      setMessage(null);
    } else {
      setMessage({ ok: false, text: [answer.message, ...answer.problems.map((p) => p.problem)].join(' ') });
    }
  };

  return (
    <section className="settings-section" aria-labelledby="settings-transfer">
      <h2 id="settings-transfer">Export and import</h2>
      <article className="settings-card" aria-labelledby="settings-export">
        <h3 id="settings-export">Export</h3>
        <p className="muted">
          Saves what an admin has set here to a file: each plugin&apos;s settings, the default look, the display defaults, the data
          types&apos; behaviour and the premade labels. The file holds no secret. Not in it: the layers, the plugins&apos; compute
          threads, <code>settings/emcc.properties</code> and the TLS credentials in <code>settings/credentials/</code>; copy those
          by hand.
        </p>
        <Button onClick={() => { void exportFile(); }} disabled={busy}>Export</Button>
      </article>
      <article className="settings-card" aria-labelledby="settings-import">
        <h3 id="settings-import">Import</h3>
        <p className="muted">
          Applies a file exported from this or another installation. Each setting is applied or skipped whole, with the same checks
          as a save; the report lists the ones skipped and why, and what the settings name that this installation lacks.
        </p>
        <Button onClick={chooseFile} disabled={busy}>Import…</Button>
        <input
          ref={picker} type="file" accept=".json,application/json" className="visually-hidden" tabIndex={-1} aria-hidden="true"
          onChange={(event) => {
            const file = event.target.files?.[0];
            event.target.value = ''; // the same file can be chosen again
            if (file !== undefined) setAsking(file);
          }}
        />
      </article>
      {busy && <p role="status" className="muted">Working…</p>}
      {message !== null && <Notice severity={message.ok ? 'info' : 'error'}>{message.text}</Notice>}
      {report !== null && <Report report={report} />}
      <ConfirmDialog
        open={asking !== null}
        title="Import settings"
        message={`Import the settings in ${asking?.name ?? ''}? The settings it holds replace this installation's; the ones that `
          + 'cannot be applied are skipped and listed.'}
        confirmLabel="Import"
        onConfirm={() => { if (asking !== null) void importFile(asking); }}
        onCancel={() => { setAsking(null); }}
      />
    </section>
  );
}

function Report({ report }: { readonly report: ImportReport }) {
  return (
    <article className="settings-card" aria-labelledby="settings-import-report">
      <h3 id="settings-import-report">Import report</h3>
      <p role="status">
        Applied: {settings(report.applied)}. Skipped: {settings(report.skipped.length)}.
        {report.applied > 0 && ' A changed default look reaches the users who keep it when they next load the page.'}
      </p>
      {report.skipped.length > 0 && (
        <>
          <h4>Skipped</h4>
          <ul aria-label="Skipped settings">
            {report.skipped.map((s) => (
              <li key={`${s.where}/${s.setting}`}>{s.where} › {s.setting}: {REASON_TEXT[s.reason]}. {s.detail}</li>
            ))}
          </ul>
        </>
      )}
      {report.warnings.length > 0 && (
        <>
          <h4>Warnings</h4>
          <ul aria-label="Warnings">
            {report.warnings.map((w) => <li key={w}>{w}</li>)}
          </ul>
        </>
      )}
    </article>
  );
}
