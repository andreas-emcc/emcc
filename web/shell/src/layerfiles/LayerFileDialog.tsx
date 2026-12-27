/**
 * ADR-0074 points 2, 3, 8 and 10 (M12 C4): the shell's two layer file dialogs, opened by `ctx.ui.openLayerExport` and
 * `ctx.ui.openLayerImport` (`dialogs.ts`).
 *
 * - **Export:** the layer's name, its object count and the highest classification first; then "Export" saves
 *   `<layer name>.emcc-layer.json`.
 * - **Import:** the file; the server checks it whole and answers the preview (the counts, the highest classification,
 *   the warnings, and each mode's outcome); the user chooses a copy or the ids kept; the job runs and the dialog
 *   follows it until it ends.
 *
 * A modal `<dialog>` with the SDK's dialog classes (`.emc2-dialog…`), so it has `ConfirmDialog`'s look and keys:
 * Escape cancels, the focus stays in it. The server checks every right, the file and the limits again.
 */
import { Button, Notice } from '@emc2/plugin-sdk';
import { useEffect, useLayoutEffect, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import { sentence, type Answer, type ImportJob, type ImportMode, type ImportPreview, type LayerFilesApi, type Problem } from './api.ts';
import type { LayerFileDialogs } from './dialogs.ts';
import { classifications, count, POLL_MS } from './texts.ts';

export function LayerFileDialogView({ dialogs, api }: { readonly dialogs: LayerFileDialogs; readonly api: LayerFilesApi }): ReactNode {
  const open = useSyncExternalStore(dialogs.subscribe, dialogs.current);
  if (open === null) return null;
  const close = () => { dialogs.close(); };
  return open.kind === 'export'
    ? <ExportDialog key={open.opened} api={api} layerId={open.layerId} onClose={close} />
    : <ImportDialog key={open.opened} api={api} workspace={open.workspace} onClose={close} />;
}

/** A modal dialog of the shell with the SDK's dialog structure; Escape and the browser's close call `onCancel`. */
function ShellDialog({ title, onCancel, children, buttons }: {
  readonly title: string;
  readonly onCancel: () => void;
  readonly children: ReactNode;
  readonly buttons: ReactNode;
}): ReactNode {
  const box = useRef<HTMLDialogElement>(null);
  const modal = useRef(false);
  const cancel = useRef(onCancel);
  useLayoutEffect(() => {
    cancel.current = onCancel;
  });
  useLayoutEffect(() => {
    const dialog = box.current;
    if (dialog === null) return undefined;
    modal.current = typeof dialog.showModal === 'function';
    if (modal.current) dialog.showModal();
    else dialog.setAttribute('open', '');
    dialog.querySelector<HTMLButtonElement>('.emc2-dialog-buttons button')?.focus();
    const onCancelEvent = (e: Event) => {
      e.preventDefault();
      cancel.current();
    };
    const onCloseEvent = () => {
      if (!dialog.open) cancel.current();
    };
    dialog.addEventListener('cancel', onCancelEvent);
    dialog.addEventListener('close', onCloseEvent);
    return () => {
      dialog.removeEventListener('cancel', onCancelEvent);
      dialog.removeEventListener('close', onCloseEvent);
      if (modal.current && dialog.open) dialog.close();
    };
  }, []);
  return (
    <dialog
      ref={box} className="emc2-backdrop" role="dialog" aria-modal="true" aria-label={title}
      onKeyDown={(e) => { if (e.key === 'Escape' && !modal.current) cancel.current(); }}
    >
      <div className="emc2-dialog layer-file-dialog">
        <h2 className="emc2-dialog-title">{title}</h2>
        <div className="emc2-dialog-message">{children}</div>
        <div className="emc2-dialog-buttons">{buttons}</div>
      </div>
    </dialog>
  );
}

function Refusal({ answer }: { readonly answer: Extract<Answer<unknown>, { ok: false }> }): ReactNode {
  return (
    <Notice severity="error">
      {answer.message}
      {answer.problems.length > 0 && (
        <ul aria-label="Problems">
          {answer.problems.map((p: Problem, i) => <li key={i}>{p.path === '' ? '' : `${p.path}: `}{p.problem}</li>)}
          {answer.more === true
            ? <li>and more problems: the check stopped here</li>
            : answer.count > answer.problems.length && <li>and {count(answer.count - answer.problems.length, 'more problem')}</li>}
        </ul>
      )}
    </Notice>
  );
}

function ExportDialog({ api, layerId, onClose }: { readonly api: LayerFilesApi; readonly layerId: string; readonly onClose: () => void }) {
  const [summary, setSummary] = useState<Awaited<ReturnType<LayerFilesApi['summary']>> | null>(null);
  const [saving, setSaving] = useState(false);
  const [result, setResult] = useState<{ readonly ok: boolean; readonly text: string } | null>(null);
  useEffect(() => {
    let live = true;
    void api.summary(layerId).then((answer) => { if (live) setSummary(answer); });
    return () => { live = false; };
  }, [api, layerId]);
  const save = async () => {
    if (summary === null || !summary.ok) return;
    setSaving(true);
    const file = await api.file(layerId);
    setSaving(false);
    if (!file.ok) {
      setResult({ ok: false, text: file.message });
      return;
    }
    const url = URL.createObjectURL(file.value);
    const link = document.createElement('a');
    link.href = url;
    link.download = summary.value.fileName;
    link.click();
    URL.revokeObjectURL(url);
    setResult({ ok: true, text: `Saved as ${summary.value.fileName}.` });
  };
  const done = result?.ok === true;
  return (
    <ShellDialog
      title="Export layer" onCancel={onClose}
      buttons={(
        <>
          <Button onClick={onClose}>{done ? 'Close' : 'Cancel'}</Button>
          {!done && (
            <Button variant="primary" onClick={() => { void save(); }} disabled={summary === null || !summary.ok || saving}>Export</Button>
          )}
        </>
      )}
    >
      {summary === null && <p role="status">Reading the layer…</p>}
      {summary !== null && !summary.ok && <Refusal answer={summary} />}
      {summary?.ok === true && (
        <>
          <p>
            Saves the layer <strong>{summary.value.name}</strong> with its {count(summary.value.objects, 'object')} as{' '}
            <code>{summary.value.fileName}</code>, every plugin&apos;s data included, as it is now.
          </p>
          <p>Highest classification: <strong>{classifications(summary.value.highestClassification)}</strong>.</p>
        </>
      )}
      {saving && <p role="status">Exporting…</p>}
      {result !== null && <Notice severity={result.ok ? 'info' : 'error'}>{result.text}</Notice>}
    </ShellDialog>
  );
}

type ImportStep =
  | { readonly step: 'file' }
  | { readonly step: 'checking'; readonly file: File }
  | { readonly step: 'preview'; readonly file: File; readonly preview: ImportPreview }
  | { readonly step: 'running'; readonly job: ImportJob | null; readonly mode: ImportMode; readonly layerName: string };

function ImportDialog({ api, workspace, onClose }: { readonly api: LayerFilesApi; readonly workspace: string; readonly onClose: () => void }) {
  const picker = useRef<HTMLInputElement>(null);
  const [step, setStep] = useState<ImportStep>({ step: 'file' });
  const [mode, setMode] = useState<ImportMode | null>(null);
  const [refusal, setRefusal] = useState<Extract<Answer<unknown>, { ok: false }> | null>(null);
  const [starting, setStarting] = useState(false);

  const check = async (file: File) => {
    setRefusal(null);
    setStep({ step: 'checking', file });
    const answer = await api.check(file, workspace);
    if (!answer.ok) {
      setRefusal(answer);
      setStep({ step: 'file' });
      return;
    }
    const preview = answer.value;
    setMode(preview.copy.refusal === null ? 'copy' : preview.keepIds.refusal === null ? 'keep-ids' : null);
    setStep({ step: 'preview', file, preview });
  };

  const start = async () => {
    if (step.step !== 'preview' || mode === null) return;
    setStarting(true);
    setRefusal(null);
    const answer = await api.start(step.file, workspace, mode);
    setStarting(false);
    if (!answer.ok) {
      setRefusal(answer);
      return;
    }
    setStep({ step: 'running', job: null, mode, layerName: step.preview.layerName });
    follow(answer.value.job);
  };

  const following = useRef<number | null>(null);
  useEffect(() => () => { if (following.current !== null) window.clearTimeout(following.current); }, []);
  const follow = (job: string) => {
    void api.job(job).then((answer) => {
      if (!answer.ok) {
        setRefusal(answer);
        return;
      }
      setStep((s) => (s.step === 'running' ? { ...s, job: answer.value } : s));
      if (answer.value.state === 'running') following.current = window.setTimeout(() => { follow(job); }, POLL_MS);
    });
  };

  const running = step.step === 'running';
  const ended = running && step.job !== null && step.job.state !== 'running';
  return (
    <ShellDialog
      title="Import layer" onCancel={onClose}
      buttons={(
        <>
          <Button onClick={onClose}>{running ? 'Close' : 'Cancel'}</Button>
          {(step.step === 'file' || step.step === 'checking') && (
            <Button variant="primary" onClick={() => { picker.current?.click(); }} disabled={step.step === 'checking'}>Choose file…</Button>
          )}
          {step.step === 'preview' && (
            <Button variant="primary" onClick={() => { void start(); }} disabled={mode === null || starting}>Import</Button>
          )}
        </>
      )}
    >
      <input
        ref={picker} type="file" accept=".json,application/json" className="visually-hidden" tabIndex={-1} aria-hidden="true"
        onChange={(event) => {
          const file = event.target.files?.[0];
          event.target.value = ''; // the same file can be chosen again
          if (file !== undefined) void check(file);
        }}
      />
      {step.step === 'file' && <p>Choose a layer file (<code>.emcc-layer.json</code>) exported from this or another emcc. It is checked whole before anything is imported.</p>}
      {step.step === 'checking' && <p role="status">Checking {step.file.name}…</p>}
      {step.step === 'preview' && <Preview preview={step.preview} mode={mode} onMode={setMode} />}
      {running && <Progress job={step.job} mode={step.mode} layerName={step.layerName} />}
      {starting && <p role="status">Starting the import…</p>}
      {refusal !== null && <Refusal answer={refusal} />}
      {ended && <span className="visually-hidden" role="status">The import has ended.</span>}
    </ShellDialog>
  );
}

function Preview({ preview, mode, onMode }: {
  readonly preview: ImportPreview;
  readonly mode: ImportMode | null;
  readonly onMode: (mode: ImportMode) => void;
}): ReactNode {
  const k = preview.keepIds;
  return (
    <>
      <p>
        The layer <strong>{preview.layerName}</strong> with {count(preview.objects, 'object')}. Highest classification:{' '}
        <strong>{classifications(preview.highestClassification)}</strong>. Labels are kept as in the file.
      </p>
      {preview.warnings.length > 0 && (
        <Notice severity="warning">
          <ul aria-label="Warnings">{preview.warnings.map((w) => <li key={w}>{w}</li>)}</ul>
        </Notice>
      )}
      <fieldset className="layer-file-modes">
        <legend>Import as</legend>
        <label>
          <input type="radio" name="layer-file-mode" checked={mode === 'copy'} disabled={preview.copy.refusal !== null}
            onChange={() => { onMode('copy'); }} />
          {' '}A copy: a new layer with new ids.
        </label>
        <p className="muted">
          {preview.copy.refusal !== null ? sentence(preview.copy.refusal)
            : `Creates a new layer and ${count(preview.objects, 'object')}.`
              +(preview.copy.externalRefsDropped > 0 ? ` ${count(preview.copy.externalRefsDropped, 'external identity', 'external identities')} dropped, since they must be unique.` : '')}
        </p>
        <label>
          <input type="radio" name="layer-file-mode" checked={mode === 'keep-ids'} disabled={k.refusal !== null}
            onChange={() => { onMode('keep-ids'); }} />
          {' '}The ids kept: importing again updates the layer.
        </label>
        <p className="muted">
          {k.refusal !== null ? sentence(k.refusal)
            : `${k.layerExists ? 'Updates the layer' : 'Creates the layer'}: ${count(k.created, 'new object')}, ${count(k.changed, 'changed object')}, `
              + `${count(k.unchanged, 'unchanged object')}, ${count(k.removed, 'object')} removed.`
              + (k.externalRefsDropped > 0 ? ` ${count(k.externalRefsDropped, 'external identity', 'external identities')} dropped, since other objects hold them.` : '')}
        </p>
        {k.otherLayersIds.length > 0 && (
          <ul aria-label="Objects of other layers">{k.otherLayersIds.map((id) => <li key={id}><code>{id}</code></li>)}</ul>
        )}
        {mode === 'keep-ids' && k.removed > 0 && (
          <Notice severity="warning">{count(k.removed, 'object')} of the layer that the file lacks will be deleted.</Notice>
        )}
      </fieldset>
    </>
  );
}

function Progress({ job, mode, layerName }: { readonly job: ImportJob | null; readonly mode: ImportMode; readonly layerName: string }): ReactNode {
  if (job === null) return <p role="status">Importing {layerName}…</p>;
  if (job.state === 'running') {
    return (
      <p role="status">
        Importing {layerName}: {job.applied.toLocaleString('en')} of {count(job.total, 'change')} applied.{' '}
        <progress max={job.total} value={job.applied} aria-label="Import progress" />
      </p>
    );
  }
  if (job.state === 'done') {
    return (
      <Notice severity="info">
        Imported {layerName}: {count(job.created, 'object')} created, {job.updated.toLocaleString('en')} updated,{' '}
        {job.deleted.toLocaleString('en')} deleted.
      </Notice>
    );
  }
  return (
    <Notice severity="error">
      The import stopped after {job.applied.toLocaleString('en')} of {count(job.total, 'change')}: {job.message ?? 'no reason given'}.
      {mode === 'keep-ids' && ' Importing the file again with the ids kept completes it.'}
    </Notice>
  );
}
