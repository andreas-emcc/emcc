import type { MenuItem } from '@emc2/plugin-sdk';
import type { Health, ReleaseVersion } from '../ServerStatus.tsx';

/** Where the server serves the release's user manual (server/app ManualConfiguration). */
export const MANUAL_PATH = '/manual/';

/** M10 (owner AMH A): where the server serves the release's Administrators Manual (server/app ManualConfiguration). */
export const ADMIN_MANUAL_PATH = '/manual/admin/';

/** M10 C3: where the server serves the release's third-party notices (server/app LicencesController). */
export const LICENCES_PATH = '/licences';

/**
 * The version line of the help menu (M9 RC2, owner ACQ): `emcc M9-RC1 · 2026-11-18 · ea32e90f`, with
 * ` · uncommitted changes` for a build from a changed tree; a developer run `emcc · dev build · SDK 1.9.0`.
 */
export function versionLine(version: ReleaseVersion | undefined): string {
  if (version === undefined) return 'emcc · version not known';
  if (version.name === 'dev') return ['emcc', 'dev build', ...(version.sdk === undefined ? [] : [`SDK ${version.sdk}`])].join(' · ');
  return [`emcc ${version.name}`, version.date, version.commit, version.dirty === true ? 'uncommitted changes' : undefined]
    .filter((part): part is string => part !== undefined && part !== '').join(' · ');
}

/**
 * The help menu's items, in groups: M10 C3's Status first (with `status`, where the menu can show it), then the
 * documents: Manual, the Administrators Manual (owner AMH A) and Licences. Each document is disabled, and says so, when
 * the release lacks it; with `health` null (not answered yet) they are disabled under their own names, and Status can be
 * chosen at once.
 */
export function helpItems(health: Pick<Health, 'manual' | 'adminManual' | 'licences'> | null, status = true): MenuItem[] {
  const statusItem: MenuItem[] = status ? [{ id: 'status', label: 'Status', group: 'status' }] : [];
  const docs: readonly [id: string, label: string, there: boolean | undefined][] = [
    ['manual', 'Manual', health?.manual],
    ['admin-manual', 'Administrators manual', health?.adminManual],
    ['licences', 'Licences', health?.licences],
  ];
  return [
    ...statusItem,
    ...docs.map(([id, label, there]): MenuItem => {
      if (health === null) return { id, label, group: 'docs', disabled: true };
      return there === true ? { id, label, group: 'docs' } : { id, label: `${label} not installed`, group: 'docs', disabled: true };
    }),
  ];
}
