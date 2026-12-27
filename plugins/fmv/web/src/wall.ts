/**
 * The wall's and the video window's rules that need no browser (brief section 15, functions 56 to 58):
 * the video window's key, the layouts, and the user document `wall`.
 */
import type { JsonObject, JsonValue } from '@emc2/plugin-sdk';
import type { StreamInfo } from './model.ts';

/** The permission to watch (brief section 5; function 59); the server checks every stream request too. */
export const WATCH = 'plugin.fmv.view';

/** The view of one stream in a window of its own (function 56). */
export const VIDEO_VIEW = 'video';

/** The wall's view (function 57). */
export const WALL_VIEW = 'wall';

/** The wall's window key: one wall per browser (function 57). */
export const WALL_KEY = 'wall';

/** The wall's size the first time it opens (V7). */
export const WALL_SIZE = { width: 1280, height: 720 } as const;

/** The user document the wall keeps (function 58). */
export const WALL_DOCUMENT = 'wall';

/** How long after the last change the wall writes its document (V7). */
export const WALL_WRITE_MILLISECONDS = 1000;

/** How long after a failed write the wall tries it again (the owner, in PCA-fmv's session, 2026-12-20). */
export const WALL_SAVE_RETRY_MILLISECONDS = 5000;

/** `wallMaxVideos`' default and range (function 54; the owner's AWS B: at most 4, so a full wall and a pop-out leave the main window a connection). */
export const WALL_MAX_DEFAULT = 4;
export const WALL_MAX_MIN = 1;
export const WALL_MAX_MAX = 4;

/** What a window or the wall says when the browser refuses a window (function 56). */
export const BLOCKED_TEXT = 'The browser blocked the window; allow pop-ups for emcc.';

/** What a view says for a link that is not in the list (function 55). */
export const NOT_IN_LIST_TEXT = 'This stream is not in the FMV list.';

/** What a window says to a user without `plugin.fmv.view` (function 59). */
export const NO_RIGHT_TEXT = 'You may not watch FMV streams.';

/** The empty wall (function 57). */
export const EMPTY_WALL_TEXT = 'No videos on the wall. Choose them under Videos.';

const NOT_KEY_CHARACTER = /[^A-Za-z0-9._-]/g;
const KEY = /^[A-Za-z0-9._-]{1,64}$/;
const VIDEO_PREFIX = 'video-';

/** FNV-1a, 32 bits, over the id's UTF-16 code units, as 8 hexadecimal digits. */
function hash8(text: string): string {
  let h = 0x811c9dc5;
  for (let i = 0; i < text.length; i++) {
    h ^= text.charCodeAt(i);
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  return h.toString(16).padStart(8, '0');
}

/**
 * The video window's key for a link (function 56; V1): `video-<link id>`, or, for an id that does not
 * fit a key's characters (1 to 64 letters, digits, `.`, `_`, `-`, with the prefix), its first 48 such
 * characters, `-` and 8 hexadecimal digits of a hash of the whole id: at most 63 characters.
 */
export function videoWindowKey(link: string): string {
  const plain = VIDEO_PREFIX + link;
  if (KEY.test(plain)) return plain;
  const kept = link.replace(NOT_KEY_CHARACTER, '').slice(0, 48);
  return `${VIDEO_PREFIX}${kept}-${hash8(link)}`;
}

/** `wallMaxVideos` from the settings: a whole number from 1 to 4, else the default 4. */
export function wallMax(settings: { readonly [name: string]: unknown }): number {
  const v = settings['wallMaxVideos'];
  return typeof v === 'number' && Number.isInteger(v) && v >= WALL_MAX_MIN && v <= WALL_MAX_MAX ? v : WALL_MAX_DEFAULT;
}

/** A layout of the grid: columns × rows. */
export interface Layout {
  readonly columns: number;
  readonly rows: number;
}

/**
 * The layouts that hold n videos with no column or row to spare (function 57; V2): c × r ≥ n,
 * (c − 1) × r < n and c × (r − 1) < n; widest first.
 */
export function layoutsFor(n: number): readonly Layout[] {
  const out: Layout[] = [];
  for (let c = n; c >= 1; c--) {
    for (let r = 1; r <= n; r++) {
      if (c * r >= n && (c - 1) * r < n && c * (r - 1) < n) out.push({ columns: c, rows: r });
    }
  }
  return out;
}

/** "Auto": columns ⌈√n⌉, rows ⌈n / columns⌉ (function 57); 1 × 1 for an empty wall. */
export function autoLayout(n: number): Layout {
  const columns = Math.max(1, Math.ceil(Math.sqrt(n)));
  return { columns, rows: Math.max(1, Math.ceil(n / columns)) };
}

/** The layout to use for n videos: the chosen one while it holds them with nothing to spare, else "Auto" (V7). */
export function layoutFor(choice: Layout | 'auto', n: number): Layout {
  if (choice !== 'auto' && layoutsFor(n).some((l) => l.columns === choice.columns && l.rows === choice.rows)) return choice;
  return autoLayout(n);
}

/** "3 × 2". */
export function layoutLabel(l: Layout): string {
  return `${l.columns.toString()} × ${l.rows.toString()}`;
}

/** The Select's value for a layout: "auto" or "3x2". */
export function layoutValue(choice: Layout | 'auto'): string {
  return choice === 'auto' ? 'auto' : `${choice.columns.toString()}x${choice.rows.toString()}`;
}

/** The layout a Select's value names, or "auto". */
export function parseLayoutValue(value: string): Layout | 'auto' {
  const m = /^([1-4])x([1-4])$/.exec(value);
  return m === null ? 'auto' : { columns: Number(m[1]), rows: Number(m[2]) };
}

/** A video on the wall: its link id, and its name, to find it again under a new id (function 58). */
export interface WallVideo {
  readonly link: string;
  readonly name: string;
}

export type WallMode = 'grid' | 'teams';

/** What the wall keeps per user (function 58). */
export interface WallChoice {
  readonly videos: readonly WallVideo[];
  readonly mode: WallMode;
  readonly layout: Layout | 'auto';
  readonly focus: string | null;
}

export const EMPTY_WALL: WallChoice = { videos: [], mode: 'grid', layout: 'auto', focus: null };

const MAX_ID = 256;

function text(v: unknown): v is string {
  return typeof v === 'string' && v.length >= 1 && v.length <= MAX_ID;
}

/**
 * Reads the user document `wall`: of its shape, or `null` for anything else (V5: dropped, not repaired).
 * At most four videos (the setting's maximum), no link twice.
 */
export function parseWallDocument(value: JsonValue | null): WallChoice | null {
  if (value === null || typeof value !== 'object' || Array.isArray(value)) return null;
  const o = value as Record<string, unknown>;
  const videos = o['videos'];
  if (!Array.isArray(videos) || videos.length > WALL_MAX_MAX) return null;
  const parsed: WallVideo[] = [];
  for (const v of videos as unknown[]) {
    if (typeof v !== 'object' || v === null || Array.isArray(v)) return null;
    const r = v as Record<string, unknown>;
    if (!text(r['link']) || typeof r['name'] !== 'string' || r['name'].length > MAX_ID) return null;
    if (parsed.some((p) => p.link === r['link'])) return null;
    parsed.push({ link: r['link'], name: r['name'] });
  }
  const mode = o['mode'];
  if (mode !== 'grid' && mode !== 'teams') return null;
  const layout = o['layout'];
  let parsedLayout: Layout | 'auto';
  if (layout === 'auto') {
    parsedLayout = 'auto';
  } else if (typeof layout === 'object' && layout !== null && !Array.isArray(layout)) {
    const l = layout as Record<string, unknown>;
    const c = l['columns'];
    const r = l['rows'];
    if (typeof c !== 'number' || typeof r !== 'number' || !Number.isInteger(c) || !Number.isInteger(r) || c < 1 || r < 1 || c > WALL_MAX_MAX || r > WALL_MAX_MAX) return null;
    parsedLayout = { columns: c, rows: r };
  } else {
    return null;
  }
  const focus = o['focus'];
  if (focus !== null && !text(focus)) return null;
  return { videos: parsed, mode, layout: parsedLayout, focus };
}

/** The user document for a choice (function 58). */
export function wallDocument(choice: WallChoice): JsonObject {
  return {
    videos: choice.videos.map((v) => ({ link: v.link, name: v.name })),
    mode: choice.mode,
    layout: choice.layout === 'auto' ? 'auto' : { columns: choice.layout.columns, rows: choice.layout.rows },
    focus: choice.focus,
  };
}

/** The first `max` videos, the rest unchecked (function 58: the limit lowered since); the same choice if nothing goes. */
export function trimmed(choice: WallChoice, max: number): WallChoice {
  if (choice.videos.length <= max) return choice;
  const videos = choice.videos.slice(0, max);
  return { ...choice, videos, focus: videos.some((v) => v.link === choice.focus) ? choice.focus : null };
}

/**
 * The wall's videos after a new list (function 58): a video whose link id is not in the list takes a
 * row of the same name that is not on the wall (a link removed and added again, or one a settings
 * change gave a new id); one with no such row stays, "not in the list". A renamed link keeps its place
 * under its new name. The same choice back if nothing changed.
 */
export function matched(choice: WallChoice, streams: readonly StreamInfo[]): WallChoice {
  const onWall = new Set(choice.videos.map((v) => v.link));
  let focus = choice.focus;
  const videos = choice.videos.map((v): WallVideo => {
    const own = streams.find((s) => s.link === v.link);
    if (own !== undefined) return own.name === v.name ? v : { link: v.link, name: own.name };
    const heir = streams.find((s) => s.name === v.name && !onWall.has(s.link));
    if (heir === undefined) return v;
    onWall.add(heir.link);
    if (focus === v.link) focus = heir.link;
    return { link: heir.link, name: heir.name };
  });
  return videos.some((v, i) => v !== choice.videos[i]) ? { ...choice, videos, focus } : choice;
}

/** The focus video's link in Teams: the user's pick while it is on the wall, else the first video (V7). */
export function focusOf(choice: WallChoice): string | null {
  return choice.videos.some((v) => v.link === choice.focus) ? choice.focus : (choice.videos[0]?.link ?? null);
}

/** The choice with its layout back to "Auto" when the chosen one no longer holds its videos with nothing to spare (V7). */
export function normalized(choice: WallChoice): WallChoice {
  if (choice.layout === 'auto') return choice;
  const l = choice.layout;
  return layoutsFor(choice.videos.length).some((x) => x.columns === l.columns && x.rows === l.rows) ? choice : { ...choice, layout: 'auto' };
}

/** The videos in the list's order, those not in it after them in their own order (function 57: the tiles follow the list). */
export function ordered(videos: readonly WallVideo[], streams: readonly StreamInfo[] | null): readonly WallVideo[] {
  if (streams === null) return videos;
  const at = (v: WallVideo): number => {
    const i = streams.findIndex((s) => s.link === v.link);
    return i < 0 ? Number.MAX_SAFE_INTEGER : i;
  };
  const sorted = videos.map((v, i) => ({ v, i })).sort((a, b) => at(a.v) - at(b.v) || a.i - b.i).map((x) => x.v);
  return sorted.every((v, i) => v === videos[i]) ? videos : sorted;
}