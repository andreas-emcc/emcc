/**
 * SDK 1.8.0 (CR-0043 part D; owner UZ A, 2026-11-14; T-203 parts C to E): what a plugin's settings
 * schema tells the shell's generated forms, beyond JSON Schema itself. Every hint is an annotation in
 * `x-emc2`, so validation does not change and a schema without hints still gets a form.
 *
 * - On an object: `groups`, the headed and folding groups of its properties.
 * - On a property: `hint` (one line, at most 80 characters), `width` (`short` or `full`), `unit`.
 * - On an array of objects: `item` (`name`, `noun`, `state`, `columns`): a table with a side form;
 *   and `item.id` (part F, CR-0047): the items' stable id, which ECore fills in and the form hides.
 * - The manifest's `icon`: a name from {@link PLUGIN_ICONS}.
 * - SDK 1.9.0 (CR-0048 point 1): a group's `description`; `kind: "tls-credential"` on a string; and
 *   the texts rule, {@link settingsTextProblem}: a title and a description on every shown setting
 *   and a description on every group, checked in each plugin's build, not by ECore or the shell.
 * - SDK 1.10.0 (CR-0056 parts 1 and 2): a group's `presets` ({@link matchingPreset},
 *   {@link applyPreset}), and on a property `field`, the name of a field the plugin's web part draws
 *   (`ctx.ui.addSettingsField`, {@link settingsField}). A plugin that uses either declares `^1.10.0`.
 * - SDK 1.11.0 (CR-0060, owner ALQ A): a condition on several fields (`allOf`, `anyOf`;
 *   {@link settingsConditionHolds}), and table columns that show what the form shows: a cell is "–"
 *   where the form hides its field, and a column may be `{ label, show }` ({@link itemTableColumns},
 *   {@link itemCell}). A plugin that uses the new shapes declares `^1.11.0`.
 *
 * The rules below are functions, so the shell and the tests read a schema alike.
 *
 * @example
 * "links": { "type": "array", "title": "Links",
 *   "x-emc2": { "item": { "name": "name", "noun": "link", "state": "enabled" } },
 *   "items": { "type": "object", "properties": { ... },
 *     "x-emc2": { "groups": [{ "id": "advanced", "label": "Advanced", "properties": ["idleSeconds"], "advanced": true }] } } }
 */
import {
  Anchor, Antenna, Bookmark, Cable, Car, Clock, Cloud, CloudSun, Compass, Crosshair, Database, Flag, Globe,
  Hexagon, Layers, List, Map as MapIcon, MapPin, Mountain, Navigation, Network, Plane, Play, Puzzle, Radar,
  Radio, Route, Satellite, Server, Shapes, Ship, Swords, Target, Truck, Users, Video, Waves, Waypoints, Wind,
} from 'lucide-react';
import type { IconComponent } from './workspace.ts';
import { positionShape } from './position.ts';

/** A condition on one sibling's value (`enabledWhen`, `visibleWhen`; data model 1.3.0 and 1.5.0): it holds when the sibling's value is in `in`. */
export interface SettingsLeafCondition {
  readonly property: string;
  readonly in: readonly (string | number | boolean)[];
}

/** SDK 1.11.0 (CR-0060 part 1): holds when all of its {@link MIN_CONDITION_ENTRIES} to {@link MAX_CONDITION_ENTRIES} conditions hold. */
export interface SettingsAllOfCondition {
  readonly allOf: readonly SettingsCondition[];
}

/** SDK 1.11.0 (CR-0060 part 1): holds when at least one of its {@link MIN_CONDITION_ENTRIES} to {@link MAX_CONDITION_ENTRIES} conditions holds. */
export interface SettingsAnyOfCondition {
  readonly anyOf: readonly SettingsCondition[];
}

/**
 * A condition in `enabledWhen` or `visibleWhen`: one sibling's value (1.3.0), or from SDK 1.11.0
 * (CR-0060 part 1, owner ALQ A) `allOf` or `anyOf` of conditions, nested at most
 * {@link MAX_CONDITION_DEPTH} levels, the outermost counted. Every leaf names a sibling of the field.
 * Evaluated by {@link settingsConditionHolds}.
 *
 * @example
 * // mode is tcp-client, or mode is udp and direction is out
 * { "anyOf": [ { "property": "mode", "in": ["tcp-client"] },
 *   { "allOf": [ { "property": "mode", "in": ["udp"] }, { "property": "direction", "in": ["out"] } ] } ] }
 */
export type SettingsCondition = SettingsLeafCondition | SettingsAllOfCondition | SettingsAnyOfCondition;

/** A headed, folding group of an object's properties (part D point 1). */
export interface SettingsGroup {
  readonly id: string;
  readonly label: string;
  /** The object's own properties, in the order shown. */
  readonly properties: readonly string[];
  /** Starts folded. */
  readonly folded?: boolean;
  /** Starts folded and goes last. */
  readonly advanced?: boolean;
  /** SDK 1.9.0 (CR-0048 point 1.2): what the group holds, 1 to {@link DESCRIPTION_MAX} characters, shown under its heading. */
  readonly description?: string;
  /**
   * SDK 1.10.0 (CR-0056 part 1; owner Q4 A, TQ2 A): 1 to {@link MAX_PRESETS} named sets of values for
   * the group's fields, offered in a Preset drop-down at the group's head beside Custom. Nothing new
   * is stored: the form shows the preset the fields match ({@link matchingPreset}), and choosing one
   * sets its fields in the draft ({@link applyPreset}). While a preset is shown, the fields it sets
   * are not; Custom shows every field. A preset sets its fields whatever their `visibleWhen` or
   * `enabledWhen`, which decide only what is shown. Also in a list item's groups.
   */
  readonly presets?: readonly SettingsPreset[];
}

/** SDK 1.10.0 (CR-0056 part 1): one preset of a {@link SettingsGroup}. */
export interface SettingsPreset {
  /** Lower case words joined by `-`, 1 to {@link PRESET_ID_MAX} characters, unique in the group. */
  readonly id: string;
  /** 1 to {@link PRESET_LABEL_MAX} characters, shown in the drop-down, e.g. "Low-bandwidth downlink". */
  readonly label: string;
  /** At least one property of **that group** and its value, each valid against the property's schema. */
  readonly values: Readonly<Record<string, unknown>>;
}

/** How an array of objects is shown as a table with a side form (part D point 3). */
export interface SettingsItem {
  /** A string property of the items that names the row and the side form's head. */
  readonly name: string;
  /** Lower case, e.g. `link`: "Add link", "Delete link?", "New link". */
  readonly noun: string;
  /** A boolean property of the items, shown as an On or Off chip. */
  readonly state?: string;
  /**
   * Up to {@link MAX_ITEM_COLUMNS} columns, shown after the name: a property of the items, or from SDK
   * 1.11.0 a {@link SettingsColumn}. A cell is "–" where the item's side form hides its field (CR-0060
   * part 2). Read them with {@link itemTableColumns} and {@link itemCell}.
   */
  readonly columns?: readonly (string | SettingsColumn)[];
  /**
   * A string property of the items that holds each item's stable id (part F, CR-0047): a UUID v7 in
   * lower case, made with the item (the form's Add, else ECore at load and at each change) and never
   * changed by emcc, so a renamed item is the same item to the plugin. Not the name, the state or a
   * column; the form does not show it ({@link formSections} with the list leaves it out).
   */
  readonly id?: string;
}

/**
 * SDK 1.11.0 (CR-0060 part 2, owner ALQ A): a column that shows, in each row, the first of its paths
 * the item's side form shows, and "–" when it shows none.
 *
 * @example
 * { "label": "Port", "show": ["/port", "/listen/port"] }
 */
export interface SettingsColumn {
  /** The header, 1 to {@link COLUMN_LABEL_MAX} characters. */
  readonly label: string;
  /**
   * 1 to {@link MAX_COLUMN_PATHS} JSON Pointers from the item: a property of the items (`/port`), or one
   * property inside an object property of the items (`/listen/port`). None is the item's name, state
   * or id, and no path is shown by two columns, a string column `port` counting as `/port`.
   */
  readonly show: readonly string[];
}

/** A field's width: short fields stand side by side. */
export type FieldWidth = 'short' | 'full';

/** The `x-emc2` annotation of a settings schema, every key optional. */
export interface SettingsAnnotation {
  /**
   * 1.2.0 a layer picker; 1.6.0 a colour picker; 1.9.0 (CR-0048 point 1.3, ADR-0062) a TLS
   * credential's name, on a string without `enum` or `pattern`: the form lists the names ECore has,
   * and empty means the link's name. 1.14.0 (CR-0068 part 4; ADR-0075) a position, on an object of
   * `{longitude, latitude, height?}` numbers or an array of 2 or 3 numbers (`positionShape`): the
   * form draws one coordinates field.
   */
  readonly kind?: 'layer' | 'colour' | 'tls-credential' | 'position';
  /** The layer picker's "New layer" (1.2.0). */
  readonly allowNew?: boolean;
  /** 1.3.0. A false condition greys the field and makes it read only; the value is kept (`visibleWhen` hides). */
  readonly enabledWhen?: SettingsCondition;
  readonly visibleWhen?: SettingsCondition;
  readonly groups?: readonly SettingsGroup[];
  readonly hint?: string;
  readonly item?: SettingsItem;
  readonly width?: FieldWidth;
  readonly unit?: string;
  /**
   * SDK 1.10.0 (CR-0056 part 2; gap G9): on a property, a list item's included, the name of a field
   * the plugin's web part draws, registered with `ctx.ui.addSettingsField` (lower case words joined by
   * `-`, 1 to {@link FIELD_NAME_MAX} characters). The property keeps its type and schema, and ECore
   * validates its value at save as any other. Without a registered component the form draws the
   * property as it would without the mark. Not with `enabledWhen`: the shell cannot grey a component
   * it does not draw.
   */
  readonly field?: string;
}

/** A settings schema as the form reads it: JSON Schema 2020-12 with `x-emc2`. */
export interface SettingsSchema {
  readonly type?: string | readonly string[];
  readonly title?: string;
  readonly description?: string;
  readonly enum?: readonly unknown[];
  readonly maxLength?: number;
  readonly readOnly?: boolean;
  readonly examples?: readonly unknown[];
  readonly properties?: Readonly<Record<string, SettingsSchema>>;
  readonly items?: SettingsSchema;
  readonly 'x-emc2'?: SettingsAnnotation;
  readonly [keyword: string]: unknown;
}

/** The longest hint, in characters. */
export const HINT_MAX = 80;
/** SDK 1.9.0: the longest setting's or group's description, in characters (the texts rule). */
export const DESCRIPTION_MAX = 512;
/** SDK 1.9.0: the longest setting's title, in characters (the texts rule). */
export const TITLE_MAX = 64;
/** The most groups on one object. */
export const MAX_GROUPS = 32;
/** The most columns an item names. */
export const MAX_ITEM_COLUMNS = 6;
/** The most columns the shell picks when an item names none. */
export const DEFAULT_ITEM_COLUMNS = 3;
/** The longest `maxLength` of a string that counts as short. */
export const SHORT_STRING_MAX = 24;
/** SDK 1.10.0: the most presets in one group. */
export const MAX_PRESETS = 16;
/** SDK 1.10.0: the longest preset id, in characters. */
export const PRESET_ID_MAX = 32;
/** SDK 1.10.0: the longest preset label, in characters. */
export const PRESET_LABEL_MAX = 32;
/** SDK 1.10.0: the longest name of a drawn field (`x-emc2.field`), in characters. */
export const FIELD_NAME_MAX = 32;
/** The most values in a condition's `in`. */
export const MAX_CONDITION_VALUES = 32;
/** SDK 1.11.0 (CR-0060): the fewest conditions in an `allOf` or `anyOf`. */
export const MIN_CONDITION_ENTRIES = 2;
/** SDK 1.11.0 (CR-0060): the most conditions in an `allOf` or `anyOf`. */
export const MAX_CONDITION_ENTRIES = 8;
/** SDK 1.11.0 (CR-0060): how deep conditions nest, the outermost counted: enough for "A, or B and C". */
export const MAX_CONDITION_DEPTH = 3;
/** SDK 1.11.0 (CR-0060): the most paths in a {@link SettingsColumn}. */
export const MAX_COLUMN_PATHS = 4;
/** SDK 1.11.0 (CR-0060): the longest {@link SettingsColumn} label, in characters. */
export const COLUMN_LABEL_MAX = 32;
/** SDK 1.10.0: the pattern of a preset's id and of a drawn field's name: lower case words joined by `-`. */
export const SETTINGS_NAME_PATTERN = '^[a-z][a-z0-9]*(-[a-z0-9]+)*$';

const annotation = (schema: SettingsSchema | undefined): SettingsAnnotation => schema?.['x-emc2'] ?? {};
const typeOf = (schema: SettingsSchema): readonly string[] =>
  schema.type === undefined ? [] : typeof schema.type === 'string' ? [schema.type] : schema.type;

/**
 * The hint under a field and the text behind its info button (part D point 2): `x-emc2.hint`, with
 * the `description` behind the button; else a `description` of up to 80 characters as the hint, and a
 * longer one behind the button only.
 */
export function fieldHint(schema: SettingsSchema): { readonly hint: string | null; readonly more: string | null } {
  const hint = annotation(schema).hint;
  const description = schema.description === undefined || schema.description.trim() === '' ? null : schema.description;
  if (hint !== undefined) return { hint, more: description };
  if (description !== null && description.length <= HINT_MAX) return { hint: description, more: null };
  return { hint: null, more: description };
}

/** Whether a property is short by its type: a number, integer, boolean, enum, colour or string of `maxLength` 24 or less. */
export function isShortByType(schema: SettingsSchema): boolean {
  if (schema.enum !== undefined) return true;
  if (annotation(schema).kind === 'colour') return true;
  const types = typeOf(schema).filter((t) => t !== 'null');
  if (types.length !== 1) return false;
  const [type] = types;
  if (type === 'number' || type === 'integer' || type === 'boolean') return true;
  return type === 'string' && schema.maxLength !== undefined && schema.maxLength <= SHORT_STRING_MAX;
}

/** A field's width (part D point 4): `x-emc2.width`, else short when {@link isShortByType}. */
export function fieldWidth(schema: SettingsSchema): FieldWidth {
  return annotation(schema).width ?? (isShortByType(schema) ? 'short' : 'full');
}

/** Whether a property is an array of objects, which the form shows as a table with a side form. */
export function isItemList(schema: SettingsSchema): boolean {
  return typeOf(schema).includes('array') && schema.items !== undefined && typeOf(schema.items).includes('object');
}

/**
 * The columns after an item's name (part D point 3): `item.columns`, else up to three properties of the
 * items that are short by type, in schema order, without the name, the state and the id.
 *
 * It gives the string columns only, and the values whatever the form shows. It works as in 1.11.0.
 *
 * @deprecated since SDK 1.11.0 (CR-0060 part 2; tagged in 1.12.0, CR-0061 part 3): use
 * {@link itemTableColumns} and {@link itemCell}, which also give a {@link SettingsColumn} and leave
 * out what the form hides.
 */
export function itemColumns(list: SettingsSchema): readonly string[] {
  const item = annotation(list).item;
  if (item?.columns !== undefined) return item.columns.filter((c): c is string => typeof c === 'string');
  return defaultColumns(list);
}

/** Up to three properties of the items that are short by type, without the name, the state and the id. */
function defaultColumns(list: SettingsSchema): readonly string[] {
  const item = annotation(list).item;
  const properties = list.items?.properties ?? {};
  return Object.entries(properties)
    .filter(([key, p]) => key !== item?.name && key !== item?.state && key !== item?.id && isShortByType(p))
    .slice(0, DEFAULT_ITEM_COLUMNS)
    .map(([key]) => key);
}

/** SDK 1.11.0 (CR-0060 part 2): one column of an item table, as {@link itemTableColumns} gives it. */
export interface ItemTableColumn {
  /** Unique among the table's columns: a string column's property, else its paths joined by spaces. */
  readonly key: string;
  /** The header: a {@link SettingsColumn}'s label, or the property's `title`; absent for a property without one, which the shell names itself. */
  readonly label?: string;
  /** JSON Pointers from the item, in order: one for a string column (`/port`). */
  readonly paths: readonly string[];
}

const pointer = (key: string) => `/${key.replaceAll('~', '~0').replaceAll('/', '~1')}`;
const tokens = (path: string): string[] | null =>
  path.startsWith('/') ? path.slice(1).split('/').map((s) => s.replaceAll('~1', '/').replaceAll('~0', '~')) : null;

/**
 * SDK 1.11.0 (CR-0060 part 2): the columns after an item's name. `item.columns` as declared, a string
 * column with its property's `title` and its one path, a {@link SettingsColumn} with its label and paths;
 * else the defaults {@link itemColumns} picks. Get each row's cell with {@link itemCell}.
 *
 * @example
 * itemTableColumns(links) // [{ key: 'direction', label: 'Direction', paths: ['/direction'] }, …,
 * //   { key: '/port /listen/port', label: 'Port', paths: ['/port', '/listen/port'] }]
 */
export function itemTableColumns(list: SettingsSchema): readonly ItemTableColumn[] {
  const declared = annotation(list).item?.columns;
  const properties = list.items?.properties ?? {};
  const named = (key: string): ItemTableColumn => {
    const title = properties[key]?.title;
    return { key, ...(title === undefined ? {} : { label: title }), paths: [pointer(key)] };
  };
  if (declared === undefined) return defaultColumns(list).map(named);
  return declared.map((c) => (typeof c === 'string' ? named(c) : { key: c.show.join(' '), label: c.label, paths: c.show }));
}

/**
 * SDK 1.11.0 (CR-0060 part 2): what a column shows for one item: the stored value of the first of its
 * paths the item's side form shows, or `undefined` ("–") when it shows none. A field is shown unless its
 * `visibleWhen` is false in the object that holds it ({@link settingsConditionHolds}; one the form cannot
 * use shows it), and a nested field also needs its object shown. The first shown path wins even when its
 * value is absent; a default is not filled in, as before.
 */
export function itemCell(list: SettingsSchema, column: ItemTableColumn, item: unknown): unknown {
  const top = list.items?.properties ?? {};
  const shown = (schema: SettingsSchema | undefined, holder: Readonly<Record<string, unknown>>, siblings: Readonly<Record<string, SettingsSchema>>, self: string) => {
    if (schema === undefined) return false;
    const when = annotation(schema).visibleWhen;
    return when === undefined || settingsConditionHolds(when, holder, siblings, self) !== false;
  };
  const record = isRecord(item) ? item : {};
  for (const path of column.paths) {
    const keys = tokens(path);
    if (keys === null || keys.length < 1 || keys.length > 2) continue;
    const [first, second] = keys as [string, string | undefined];
    if (!shown(top[first], record, top, first)) continue;
    if (second === undefined) return record[first];
    const inner = top[first]!.properties ?? {};
    const object = isRecord(record[first]) ? record[first] : {};
    if (!shown(inner[second], object, inner, second)) continue;
    return object[second];
  }
  return undefined;
}

/**
 * SDK 1.11.0 (CR-0060 part 1): whether a condition holds in `object`, the object that holds the field
 * and its siblings, whose schemas are `properties`: `true` or `false`; `null` when the form cannot use
 * it (a leaf naming no sibling, or the field itself when `self` is given; an `in` that is empty or not
 * of strings, numbers and booleans; a compound that breaks the shape), and then as a whole, never in part.
 * A leaf holds when the sibling's value, else its `default`, is in `in` (JSON equality), and also when
 * there is neither; `allOf` when all hold, `anyOf` when one does. The shell's form and its table use it.
 *
 * @example
 * settingsConditionHolds({ allOf: [{ property: 'mode', in: ['udp'] }, { property: 'direction', in: ['out'] }] },
 *   { mode: 'udp', direction: 'in' }, links.items.properties) // false
 */
export function settingsConditionHolds(
  condition: unknown, object: Readonly<Record<string, unknown>>, properties: Readonly<Record<string, SettingsSchema>>, self?: string,
): boolean | null {
  if (conditionProblem(condition, Object.keys(properties), self ?? null) !== null) return null;
  const holds = (c: SettingsCondition): boolean => {
    if ('allOf' in c) return c.allOf.every(holds);
    if ('anyOf' in c) return c.anyOf.some(holds);
    const value = Object.hasOwn(object, c.property) ? object[c.property] : properties[c.property]?.default;
    return value === undefined || c.in.some((v) => jsonEqual(v, value));
  };
  return holds(condition as SettingsCondition);
}

/**
 * SDK 1.12.0 (CR-0061 part 2): why the form cannot use a condition, or `null` when it can, with
 * {@link settingsConditionHolds}' arguments: the condition, the schemas of the field's siblings, and the
 * field itself (`self`), which a condition may not name. The reason is in the words the hints check
 * uses after the key, e.g. `allOf/1 names mode, not a sibling` or `needs 2 to 8 conditions in anyOf`.
 * `settingsConditionHolds` gives `null` exactly when this gives a reason: one check for both.
 *
 * @example
 * settingsConditionProblem({ property: 'mode', in: [] }, links.items.properties) // 'needs 1 to 32 values in in'
 * settingsConditionProblem({ property: 'mode', in: ['udp'] }, links.items.properties) // null
 */
export function settingsConditionProblem(
  condition: unknown, properties: Readonly<Record<string, SettingsSchema>>, self?: string,
): string | null {
  return conditionProblem(condition, Object.keys(properties), self ?? null);
}

const capital = (s: string) => (s === '' ? s : s[0]!.toUpperCase() + s.slice(1));

/** The words for an item (part D point 3): from `item.noun`, else the list's title, else "item". */
export function itemWords(list: SettingsSchema): { readonly noun: string; readonly add: string; readonly remove: string; readonly fresh: string } {
  const noun = annotation(list).item?.noun ?? (list.items?.title ?? list.title ?? 'item').toLowerCase();
  return { noun, add: `Add ${noun}`, remove: `Delete ${noun}?`, fresh: `New ${noun}` };
}

/**
 * An item's name in the table and its side form's head (part D point 3): its `item.name` property when
 * not empty; else "New link" for an item not yet saved, and "Link 3" (its place, from 1) for one saved.
 * A list without `item` names each row by the items' title or the list's: "Link 3".
 */
export function itemName(list: SettingsSchema, value: unknown, index: number, saved: boolean): string {
  const item = annotation(list).item;
  if (item === undefined) return `${list.items?.title ?? list.title ?? 'Item'} ${index + 1}`;
  const name = value !== null && typeof value === 'object' ? (value as Record<string, unknown>)[item.name] : undefined;
  if (typeof name === 'string' && name.trim() !== '') return name;
  return saved ? `${capital(item.noun)} ${index + 1}` : `New ${item.noun}`;
}

/**
 * An item's stable id (part F, CR-0047): the value of the property its list's `item.id` names, when a
 * string that is not empty; else null, also for a list without `item.id`. The shell keeps a list's
 * rows by it and gives a new item the web SDK's `uuidv7()`; ECore fills in a missing one.
 */
export function itemId(list: SettingsSchema, value: unknown): string | null {
  const key = annotation(list).item?.id;
  if (key === undefined || value === null || typeof value !== 'object' || Array.isArray(value)) return null;
  const id = (value as Record<string, unknown>)[key];
  return typeof id === 'string' && id !== '' ? id : null;
}

/** A section of a generated form (part D point 1). */
export interface FormSection {
  /** The group's id, the nested object's property, or null for the first, unheaded section. */
  readonly id: string | null;
  readonly label: string | null;
  readonly properties: readonly string[];
  readonly folded: boolean;
  readonly advanced: boolean;
  /** SDK 1.9.0: a group's description, when it has one. */
  readonly description?: string;
  /** SDK 1.10.0: a group's presets, when it has them; pass the section to {@link matchingPreset} and {@link applyPreset}. */
  readonly presets?: readonly SettingsPreset[];
  /** For a nested object's section: its property, whose own schema gives its fields. */
  readonly object?: string;
}

/**
 * An object's form in sections (part D point 1), in this order: the properties in no group, without a
 * heading; the groups that are not advanced, as declared; each nested object in no group, under its
 * `title`; the advanced groups, folded. Empty sections are left out.
 *
 * For an item's side form, pass its list too (`formSections(list.items, list)`): the property the
 * list's `item.id` names is left out, also from a group (part F, CR-0047). The form keeps its value.
 */
export function formSections(schema: SettingsSchema, list?: SettingsSchema): readonly FormSection[] {
  const id = list !== undefined && list.items === schema ? annotation(list).item?.id : undefined;
  const shown = (key: string) => key !== id;
  const properties = schema.properties ?? {};
  const groups = (annotation(schema).groups ?? []).map((g) => (g.properties.every(shown) ? g : { ...g, properties: g.properties.filter(shown) }));
  const grouped = new Set(groups.flatMap((g) => g.properties));
  const free = Object.keys(properties).filter((key) => !grouped.has(key) && shown(key));
  const isObject = (key: string) => {
    const p = properties[key]!;
    return typeOf(p).includes('object') && p.properties !== undefined && !isItemList(p);
  };
  const of = (g: SettingsGroup): FormSection => ({
    id: g.id, label: g.label, properties: g.properties, folded: g.advanced === true || g.folded === true, advanced: g.advanced === true,
    ...(g.description !== undefined ? { description: g.description } : {}),
    ...(g.presets !== undefined ? { presets: g.presets } : {}),
  });
  const sections: FormSection[] = [
    { id: null, label: null, properties: free.filter((k) => !isObject(k)), folded: false, advanced: false },
    ...groups.filter((g) => g.advanced !== true).map(of),
    ...free.filter(isObject).map((k): FormSection => ({ id: k, label: properties[k]!.title ?? k, properties: [k], folded: false, advanced: false, object: k })),
    ...groups.filter((g) => g.advanced === true).map(of),
  ];
  return sections.filter((s) => s.properties.length > 0);
}

/** JSON equality: the same type and value, numbers exact, objects by their keys in any order. */
function jsonEqual(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (Array.isArray(a)) return Array.isArray(b) && a.length === b.length && a.every((x, i) => jsonEqual(x, b[i]));
  if (!isRecord(a) || !isRecord(b)) return false;
  const keys = Object.keys(a);
  return keys.length === Object.keys(b).length && keys.every((k) => Object.hasOwn(b, k) && jsonEqual(a[k], b[k]));
}

/** What holds presets: a {@link SettingsGroup}, or a {@link FormSection} made from one. */
export interface PresetHolder {
  readonly presets?: readonly SettingsPreset[];
}

/**
 * SDK 1.10.0 (CR-0056 part 1 point 2): the id of the preset the form shows for `values` (the values
 * of the object that holds the group, e.g. the draft of a list item), or null for Custom. A preset
 * matches when each of its values equals the field's by JSON equality, numbers exact; a field
 * absent from `values` counts at its `default` in `schema` (the object's schema), when given. **The
 * form passes `schema`**, so that a saved setting that relies on its defaults shows its preset, not
 * Custom. The first matching preset wins. This is also how a saved setting comes back: nothing else is stored.
 *
 * @example
 * matchingPreset(group, { width: 640, rate: 10 }) // 'low-bandwidth', or null for Custom
 */
export function matchingPreset(group: PresetHolder, values: Readonly<Record<string, unknown>>, schema?: SettingsSchema): string | null {
  const valueOf = (key: string): unknown => (values[key] !== undefined ? values[key] : schema?.properties?.[key]?.default);
  const preset = (group.presets ?? []).find((p) => Object.entries(p.values).every(([key, value]) => jsonEqual(valueOf(key), value)));
  return preset?.id ?? null;
}

/**
 * SDK 1.10.0 (CR-0056 part 1 point 2): the values after choosing `presetId`: a copy of `values` with
 * the preset's fields set to (copies of) its values, the other fields as they were. `null`, Custom,
 * changes no value. The form saves the result as any other change of its draft.
 *
 * @throws RangeError if `presetId` names no preset of the group
 */
export function applyPreset(group: PresetHolder, presetId: string | null, values: Readonly<Record<string, unknown>>): Record<string, unknown> {
  if (presetId === null) return { ...values };
  const preset = (group.presets ?? []).find((p) => p.id === presetId);
  if (preset === undefined) throw new RangeError(`no preset ${presetId} in the group`);
  return { ...values, ...structuredClone(preset.values) };
}

/** SDK 1.10.0 (CR-0056 part 2): the name of the field the plugin draws for this property (`x-emc2.field`), or null. */
export function settingsField(schema: SettingsSchema): string | null {
  return annotation(schema).field ?? null;
}

/**
 * The plugins' icons (part D point 7): the names a manifest's `icon` may give, Lucide icons. The list
 * grows in a minor SDK; the shell shows a name it does not know, or none, as its neutral icon. SDK
 * 1.8.0 part E (CR-0044 E4) adds `Video`.
 */
export const PLUGIN_ICONS: Readonly<Record<string, IconComponent>> = Object.freeze({
  Anchor, Antenna, Bookmark, Cable, Car, Clock, Cloud, CloudSun, Compass, Crosshair, Database, Flag, Globe,
  Hexagon, Layers, List, Map: MapIcon, MapPin, Mountain, Navigation, Network, Plane, Play, Puzzle, Radar,
  Radio, Route, Satellite, Server, Shapes, Ship, Swords, Target, Truck, Users, Video, Waves, Waypoints, Wind,
});

/** The pattern of a manifest's `icon`, as the data model's schema has it. */
export const PLUGIN_ICON_PATTERN = '^[A-Z][A-Za-z0-9]*$';

/** The icon a manifest's `icon` names, or null for none or a name not in {@link PLUGIN_ICONS}. */
export function pluginIcon(name: unknown): IconComponent | null {
  return typeof name === 'string' && Object.hasOwn(PLUGIN_ICONS, name) ? PLUGIN_ICONS[name]! : null;
}

const KEYS = new Set(['kind', 'allowNew', 'enabledWhen', 'visibleWhen', 'groups', 'hint', 'item', 'width', 'unit', 'field']);
const NAME = new RegExp(SETTINGS_NAME_PATTERN);
const isRecord = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === 'object' && !Array.isArray(v);
const nonEmpty = (v: unknown): v is string => typeof v === 'string' && v.trim() !== '';

/**
 * Why a condition cannot be used, or null: a leaf (1.3.0) or, from SDK 1.11.0 (CR-0060 part 1), an
 * `allOf` or `anyOf`; a problem inside a compound names its place, e.g. `anyOf/1/allOf/0 names nope, not a sibling`.
 */
function conditionProblem(value: unknown, siblings: readonly string[] | null, self: string | null, level = 1): string | null {
  if (!isRecord(value)) return 'is not an object';
  const compound = Object.hasOwn(value, 'allOf') ? 'allOf' : Object.hasOwn(value, 'anyOf') ? 'anyOf' : null;
  if (compound !== null) {
    if (Object.keys(value).length !== 1) return `has a key beside ${compound}`;
    if (level >= MAX_CONDITION_DEPTH) return `nests deeper than ${MAX_CONDITION_DEPTH} levels`;
    const entries = value[compound];
    if (!Array.isArray(entries) || entries.length < MIN_CONDITION_ENTRIES || entries.length > MAX_CONDITION_ENTRIES) {
      return `needs ${MIN_CONDITION_ENTRIES} to ${MAX_CONDITION_ENTRIES} conditions in ${compound}`;
    }
    for (const [i, entry] of entries.entries()) {
      const problem = conditionProblem(entry, siblings, self, level + 1);
      if (problem !== null) return `${compound}/${i}${/^(allOf|anyOf)\/\d+ /.test(problem) ? '/' : ' '}${problem}`;
    }
    return null;
  }
  if (Object.keys(value).some((k) => k !== 'property' && k !== 'in')) return 'has a key other than property and in (or allOf or anyOf alone)';
  if (!nonEmpty(value.property)) return 'has no property';
  if (siblings !== null && !siblings.includes(value.property)) return `names ${value.property}, not a sibling`;
  if (value.property === self) return 'names the field itself';
  const values = value.in;
  if (!Array.isArray(values) || values.length < 1 || values.length > MAX_CONDITION_VALUES) return `needs 1 to ${MAX_CONDITION_VALUES} values in in`;
  if (values.some((v) => !['string', 'number', 'boolean'].includes(typeof v))) return 'has a value in in that is not a string, number or boolean';
  return null;
}

function groupsProblem(value: unknown, schema: Record<string, unknown>): string | null {
  const properties = isRecord(schema.properties) ? Object.keys(schema.properties) : null;
  if (properties === null) return 'is on a schema without properties';
  if (!Array.isArray(value) || value.length > MAX_GROUPS) return `is not a list of at most ${MAX_GROUPS} groups`;
  const ids = new Set<string>();
  const seen = new Set<string>();
  for (const [i, g] of value.entries()) {
    if (!isRecord(g)) return `${i} is not an object`;
    if (Object.keys(g).some((k) => !['id', 'label', 'properties', 'folded', 'advanced', 'description', 'presets'].includes(k))) return `${i} has an unknown key`;
    if (!nonEmpty(g.id) || ids.has(g.id)) return `${i} has no id, or one used twice`;
    ids.add(g.id);
    if (!nonEmpty(g.label)) return `${i} has no label`;
    if (g.description !== undefined && (!nonEmpty(g.description) || g.description.length > DESCRIPTION_MAX)) return `${i}'s description is not 1 to ${DESCRIPTION_MAX} characters`;
    if (g.folded !== undefined && typeof g.folded !== 'boolean') return `${i}'s folded is not a boolean`;
    if (g.advanced !== undefined && typeof g.advanced !== 'boolean') return `${i}'s advanced is not a boolean`;
    if (!Array.isArray(g.properties) || g.properties.length === 0) return `${i} has no properties`;
    for (const p of g.properties) {
      if (typeof p !== 'string' || !properties.includes(p)) return `${i} names ${String(p)}, not a property of the object`;
      if (seen.has(p)) return `${i} names ${p}, already in a group`;
      seen.add(p);
    }
    if (g.presets !== undefined) {
      const problem = presetsProblem(g.presets, g.properties as string[], schema.properties as Record<string, unknown>);
      if (problem !== null) return `${i}'s presets ${problem}`;
    }
  }
  return null;
}

function presetsProblem(value: unknown, properties: readonly string[], schemas: Record<string, unknown>): string | null {
  if (!Array.isArray(value) || value.length < 1 || value.length > MAX_PRESETS) return `is not a list of 1 to ${MAX_PRESETS} presets`;
  const ids = new Set<string>();
  for (const [i, p] of value.entries()) {
    if (!isRecord(p)) return `${i} is not an object`;
    if (Object.keys(p).some((k) => !['id', 'label', 'values'].includes(k))) return `${i} has an unknown key`;
    if (typeof p.id !== 'string' || p.id.length > PRESET_ID_MAX || !NAME.test(p.id)) return `${i}'s id is not 1 to ${PRESET_ID_MAX} lower case words joined by -`;
    if (ids.has(p.id)) return `${i}'s id ${p.id} is used twice`;
    ids.add(p.id);
    if (!nonEmpty(p.label) || p.label.length > PRESET_LABEL_MAX) return `${i}'s label is not 1 to ${PRESET_LABEL_MAX} characters`;
    if (!isRecord(p.values) || Object.keys(p.values).length === 0) return `${i}'s values is not an object of at least one property`;
    for (const [key, v] of Object.entries(p.values)) {
      if (!properties.includes(key)) return `${i} sets ${key}, not a property of the group`;
      const problem = valueProblem(schemas[key], v);
      if (problem !== null) return `${i}'s value of ${key} ${problem}`;
    }
  }
  return null;
}

const typeMatches = (type: string, v: unknown): boolean => {
  switch (type) {
    case 'null': return v === null;
    case 'boolean': return typeof v === 'boolean';
    case 'number': return typeof v === 'number' && Number.isFinite(v);
    case 'integer': return typeof v === 'number' && Number.isInteger(v);
    case 'string': return typeof v === 'string';
    case 'array': return Array.isArray(v);
    case 'object': return isRecord(v);
    default: return false;
  }
};

/**
 * Why `value` breaks `schema`, or null: the keywords a settings field uses (`type`, `const`, `enum`,
 * the number, string and array limits, `pattern`, `items`, `properties`, `required` and
 * `additionalProperties`). Others (`format`, `if`, `allOf`, `$ref` and the like) are not checked
 * here; ECore validates every value at save.
 */
function valueProblem(schema: unknown, value: unknown): string | null {
  if (schema === false) return 'is refused by its schema';
  if (!isRecord(schema)) return null;
  const types = typeOf(schema as SettingsSchema);
  if (types.length > 0 && !types.some((t) => typeMatches(t, value))) return `is not of type ${types.join(' or ')}`;
  if (schema.const !== undefined && !jsonEqual(schema.const, value)) return 'is not its const';
  if (Array.isArray(schema.enum) && !schema.enum.some((e) => jsonEqual(e, value))) return 'is not in its enum';
  const n = (key: string) => (typeof schema[key] === 'number' ? schema[key] : undefined);
  if (typeof value === 'number') {
    const [min, max, xmin, xmax, step] = [n('minimum'), n('maximum'), n('exclusiveMinimum'), n('exclusiveMaximum'), n('multipleOf')];
    if (min !== undefined && value < min) return `is below ${min}`;
    if (max !== undefined && value > max) return `is above ${max}`;
    if (xmin !== undefined && value <= xmin) return `is not above ${xmin}`;
    if (xmax !== undefined && value >= xmax) return `is not below ${xmax}`;
    if (step !== undefined && Math.abs(value / step - Math.round(value / step)) > 1e-9) return `is not a multiple of ${step}`;
  }
  if (typeof value === 'string') {
    const length = [...value].length;
    const [min, max] = [n('minLength'), n('maxLength')];
    if (min !== undefined && length < min) return `is shorter than ${min}`;
    if (max !== undefined && length > max) return `is longer than ${max}`;
    if (typeof schema.pattern === 'string') {
      let pattern: RegExp;
      try {
        pattern = new RegExp(schema.pattern, 'u');
      } catch {
        return `cannot be checked: its pattern ${schema.pattern} is not a valid regular expression`;
      }
      if (!pattern.test(value)) return `does not match ${schema.pattern}`;
    }
  }
  if (Array.isArray(value)) {
    const [min, max] = [n('minItems'), n('maxItems')];
    if (min !== undefined && value.length < min) return `has fewer than ${min} items`;
    if (max !== undefined && value.length > max) return `has more than ${max} items`;
    if (schema.uniqueItems === true && value.some((x, i) => value.findIndex((y) => jsonEqual(x, y)) !== i)) return 'has an item twice';
    for (const [i, x] of value.entries()) {
      const problem = valueProblem(schema.items, x);
      if (problem !== null) return `item ${i} ${problem}`;
    }
  }
  if (isRecord(value)) {
    const properties = isRecord(schema.properties) ? schema.properties : {};
    const missing = Array.isArray(schema.required) ? schema.required.find((k) => typeof k === 'string' && !Object.hasOwn(value, k)) : undefined;
    if (missing !== undefined) return `has no ${String(missing)}`;
    for (const [key, x] of Object.entries(value)) {
      const problem = Object.hasOwn(properties, key) ? valueProblem(properties[key], x)
        : schema.additionalProperties === undefined ? null : valueProblem(schema.additionalProperties, x);
      if (problem !== null) return `.${key} ${problem}`;
    }
  }
  return null;
}

function itemProblem(value: unknown, schema: Record<string, unknown>): string | null {
  const items = schema.items;
  if (!isRecord(items) || !isRecord(items.properties)) return 'is not on an array of objects with properties';
  const properties = items.properties as Record<string, SettingsSchema>;
  if (!isRecord(value)) return 'is not an object';
  if (Object.keys(value).some((k) => !['name', 'noun', 'state', 'columns', 'id'].includes(k))) return 'has an unknown key';
  const has = (key: unknown, type: string) => typeof key === 'string' && Object.hasOwn(properties, key) && typeOf(properties[key]!).includes(type);
  if (!has(value.name, 'string')) return 'name is not a string property of the items';
  if (typeof value.noun !== 'string' || !/^[a-z][a-z -]{0,31}$/.test(value.noun)) return 'noun is not 1 to 32 lower case letters';
  if (value.state !== undefined && !has(value.state, 'boolean')) return 'state is not a boolean property of the items';
  const shownPaths = new Map<string, 'name' | 'path'>();
  if (value.columns !== undefined) {
    const columns = value.columns;
    if (!Array.isArray(columns) || columns.length > MAX_ITEM_COLUMNS) return `columns is not a list of at most ${MAX_ITEM_COLUMNS}`;
    for (const [i, c] of columns.entries()) {
      const problem = columnProblem(c, properties, value, shownPaths);
      if (problem !== null) return isRecord(c) ? `columns/${i} ${problem}` : `columns ${problem}`;
    }
  }
  if (value.id !== undefined) {
    if (!has(value.id, 'string')) return 'id is not a string property of the items';
    if (value.id === value.name || value.id === value.state) return 'id is also the name or the state';
    if (shownPaths.has(pointer(value.id as string))) return 'id is also a column';
    const groups = isRecord(items['x-emc2']) ? items['x-emc2'].groups : undefined;
    if (Array.isArray(groups) && groups.some((g) => isRecord(g) && Array.isArray(g.properties) && g.properties.includes(value.id))) return 'id is in a group of the items';
  }
  return null;
}

/**
 * Why a column of `item.columns` is wrong, or null: a property of the items (1.8.0), or a
 * {@link SettingsColumn} (SDK 1.11.0, CR-0060 part 2). `seen` collects the paths shown so far, and by
 * which kind of column, so that no field is shown by two columns. A string column keeps 1.8.0's messages.
 */
function columnProblem(c: unknown, properties: Record<string, SettingsSchema>, item: Record<string, unknown>, seen: Map<string, 'name' | 'path'>): string | null {
  const add = (path: string) => {
    if (seen.has(path)) return `shows ${path}, which another column shows`;
    seen.set(path, 'path');
    return null;
  };
  if (typeof c === 'string') {
    if (!Object.hasOwn(properties, c)) return `names ${c}, not a property of the items`;
    const before = seen.get(pointer(c));
    if (before === 'name') return 'names a property twice';
    if (before === 'path') return `names ${c}, which another column shows`;
    seen.set(pointer(c), 'name');
    return null;
  }
  if (!isRecord(c)) return `names ${String(c)}, not a property of the items`;
  if (Object.keys(c).some((k) => k !== 'label' && k !== 'show')) return 'has a key other than label and show';
  if (!nonEmpty(c.label) || c.label.length > COLUMN_LABEL_MAX) return `label is not 1 to ${COLUMN_LABEL_MAX} characters`;
  if (!Array.isArray(c.show) || c.show.length < 1 || c.show.length > MAX_COLUMN_PATHS) return `show is not a list of 1 to ${MAX_COLUMN_PATHS} paths`;
  for (const path of c.show as unknown[]) {
    const keys = typeof path === 'string' ? tokens(path) : null;
    if (keys === null || keys.length < 1 || keys.length > 2 || keys.some((k) => k === '')) return `show has ${String(path)}, not a JSON Pointer to a property or one inside an object property`;
    const [first, second] = keys as [string, string | undefined];
    if (!Object.hasOwn(properties, first)) return `show has ${path as string}, but ${first} is not a property of the items`;
    if (second === undefined && (first === item.name || first === item.state || first === item.id)) return `show has ${path as string}, the item's name, state or id`;
    if (second !== undefined) {
      const inner = properties[first]!.properties;
      if (!typeOf(properties[first]!).includes('object') || inner === undefined || !Object.hasOwn(inner, second)) return `show has ${path as string}, not a property inside an object property`;
    }
    const problem = add(path as string);
    if (problem !== null) return problem;
  }
  return null;
}

/** The colour pattern a `kind` `colour` field carries, `#RRGGBB`. */
const COLOUR_PATTERN = '^#[0-9A-Fa-f]{6}$';

function annotationProblem(value: unknown, schema: Record<string, unknown>, siblings: readonly string[] | null, depth: number, self: string | null): string | null {
  if (!isRecord(value)) return 'is not an object';
  const unknown = Object.keys(value).find((k) => !KEYS.has(k));
  if (unknown !== undefined) return `has the unknown key ${unknown}`;
  if (value.kind !== undefined && value.kind !== 'layer' && value.kind !== 'colour' && value.kind !== 'tls-credential' && value.kind !== 'position') return 'kind is not layer, colour, tls-credential or position';
  if (value.kind === 'position' && positionShape(schema as SettingsSchema) === null) {
    return 'kind position is not on an object of {longitude, latitude, height?} numbers or an array of 2 or 3 numbers';
  }
  if (value.kind === 'tls-credential') {
    const types = typeOf(schema as SettingsSchema).filter((t) => t !== 'null');
    if (types.length !== 1 || types[0] !== 'string') return 'kind tls-credential is on a field that is not a string';
    if (schema.enum !== undefined || schema.pattern !== undefined) return 'kind tls-credential is on a string with an enum or a pattern';
  }
  if (value.kind === 'colour') {
    const types = typeOf(schema as SettingsSchema).filter((t) => t !== 'null');
    if (types.length !== 1 || types[0] !== 'string' || schema.pattern !== COLOUR_PATTERN) return `kind colour is not on a string with the pattern ${COLOUR_PATTERN}`;
  }
  if (value.kind === 'layer') {
    const properties = isRecord(schema.properties) ? Object.keys(schema.properties) : [];
    if (!properties.includes('name') || properties.some((p) => p !== 'id' && p !== 'name')) return 'kind layer is not on an object of {id?, name}';
  }
  if (value.allowNew !== undefined && typeof value.allowNew !== 'boolean') return 'allowNew is not a boolean';
  if (value.allowNew !== undefined && value.kind !== 'layer') return 'allowNew is on a field without kind layer';
  for (const key of ['enabledWhen', 'visibleWhen'] as const) {
    if (value[key] === undefined) continue;
    const problem = conditionProblem(value[key], siblings, self);
    if (problem !== null) return `${key} ${problem}`;
  }
  if (value.groups !== undefined) {
    if (depth > 1) return 'groups is on an object nested deeper than one level (the page, a nested object or an item only)';
    const problem = groupsProblem(value.groups, schema);
    if (problem !== null) return `groups ${problem}`;
  }
  if (value.hint !== undefined && (!nonEmpty(value.hint) || value.hint.length > HINT_MAX)) return `hint is not 1 to ${HINT_MAX} characters`;
  if (value.item !== undefined) {
    const problem = itemProblem(value.item, schema);
    if (problem !== null) return `item ${problem}`;
  }
  if (value.width !== undefined && value.width !== 'short' && value.width !== 'full') return 'width is not short or full';
  if (value.unit !== undefined) {
    if (typeof value.unit !== 'string' || value.unit.length < 1 || value.unit.length > 8) return 'unit is not 1 to 8 characters';
    const types = typeOf(schema as SettingsSchema);
    if (!types.includes('number') && !types.includes('integer')) return 'unit is on a field that is not a number';
  }
  if (value.field !== undefined) {
    if (typeof value.field !== 'string' || value.field.length > FIELD_NAME_MAX || !NAME.test(value.field)) return `field is not 1 to ${FIELD_NAME_MAX} lower case words joined by -`;
    if (self === null) return 'field is not on a property';
    if (value.enabledWhen !== undefined) return 'field is drawn by the plugin, so it cannot carry enabledWhen';
  }
  return null;
}

/**
 * The first wrong `x-emc2` annotation in a settings schema, as "<JSON pointer>/x-emc2: <problem>", or
 * null (part D point 8). It checks every key the data model documents (1.2.0 to 1.10.0): a condition
 * names a sibling, a group the object's own properties, an item its items' properties (its `id` a
 * string property apart from its name, state, columns and groups; part F), a hint is at
 * most 80 characters, a unit sits on a number, groups sit no deeper than one nested object (an item
 * schema counts as a page), a condition does not name its own field, `colour` sits on a string with
 * the pattern `#RRGGBB`, `layer` on an object of `{id?, name}`, and `allowNew` only with `layer`.
 * From 1.10.0 (CR-0056): a group's `presets` are 1 to 16, each with an id unique in the group, a
 * label, and values for the group's own properties only, each valid against its property's schema
 * (by the keywords a settings field uses; ECore checks the rest at save); a `field` name sits on a
 * property, without `enabledWhen`. From 1.11.0 (CR-0060): a condition may be `allOf` or `anyOf` of 2 to
 * 8 conditions, at most 3 levels deep, every leaf as before; a column may be `{ label, show }`, its
 * paths properties of the items or one level inside an object property, not the name, state or id,
 * and no path shown by two columns. Run on every plugin's settings by the SDK's tests.
 */
export function settingsHintsProblem(schema: unknown): string | null {
  // depth: how many object properties down from the page or an item schema
  const walk = (node: unknown, path: string, siblings: readonly string[] | null, depth: number, self: string | null = null): string | null => {
    if (Array.isArray(node)) {
      for (const [i, n] of node.entries()) {
        const problem = walk(n, `${path}/${i}`, null, depth);
        if (problem !== null) return problem;
      }
      return null;
    }
    if (!isRecord(node)) return null;
    if (node['x-emc2'] !== undefined) {
      const problem = annotationProblem(node['x-emc2'], node, siblings, depth, self);
      if (problem !== null) return `${path}/x-emc2: ${problem}`;
    }
    for (const [key, child] of Object.entries(node)) {
      if (key === 'x-emc2' || key === 'default' || key === 'examples' || key === 'const' || key === 'enum') continue;
      if (key === 'properties' && isRecord(child)) {
        const names = Object.keys(child);
        for (const [name, property] of Object.entries(child)) {
          const problem = walk(property, `${path}/properties/${name}`, names, depth + 1, name);
          if (problem !== null) return problem;
        }
        continue;
      }
      const problem = walk(child, `${path}/${key}`, null, key === 'items' ? 0 : depth);
      if (problem !== null) return problem;
    }
    return null;
  };
  return walk(schema, '', null, 0);
}

/**
 * SDK 1.9.0 (CR-0048 point 1.1; ADR-0060 point 2, owner Q11 A): the first setting or group of a
 * settings schema that does not explain itself, as "<JSON pointer>: <problem>", or null. Every
 * property the form shows has a `title` (1 to {@link TITLE_MAX} characters) and a `description` (1
 * to {@link DESCRIPTION_MAX}), at every depth, inside an array's `items` too, and every group in
 * `x-emc2.groups` a `description`.
 *
 * **Exempt:** the property an `item.id` names (never shown, CR-0047), and the properties inside a
 * field with an `x-emc2` `kind` (a layer's `id` and `name`), which the form draws as one; so also
 * inside the items of a list whose `items` carry the `kind` `layer` (a list of layer pickers, e.g. `cot`'s
 * `sourceLayers`): the list has its title and description, each item is one field.
 *
 * A build rule: the template's manifest guard calls it, so each plugin's build checks it. ECore and
 * the shell do not, so a plugin without the texts still loads, and the form shows the property's key.
 *
 * @example
 * settingsTextProblem({ type: 'object', properties: { port: { type: 'integer', title: 'Port' } } })
 * // '/properties/port: has no description'
 */
export function settingsTextProblem(schema: unknown): string | null {
  const texts = (node: Record<string, unknown>, path: string): string | null => {
    if (!nonEmpty(node.title) || node.title.length > TITLE_MAX) return `${path}: has no title of 1 to ${TITLE_MAX} characters`;
    if (!nonEmpty(node.description) || node.description.length > DESCRIPTION_MAX) return `${path}: has no description of 1 to ${DESCRIPTION_MAX} characters`;
    return null;
  };
  // An object schema's own properties and groups; `hidden` is the property an item.id names.
  const object = (node: Record<string, unknown>, path: string, hidden: string | undefined): string | null => {
    const groups = isRecord(node['x-emc2']) ? node['x-emc2'].groups : undefined;
    if (Array.isArray(groups)) {
      for (const [i, g] of groups.entries()) {
        if (isRecord(g) && (!nonEmpty(g.description) || g.description.length > DESCRIPTION_MAX)) {
          return `${path}/x-emc2/groups/${i}: has no description of 1 to ${DESCRIPTION_MAX} characters`;
        }
      }
    }
    if (!isRecord(node.properties)) return null;
    for (const [name, property] of Object.entries(node.properties)) {
      if (name === hidden || !isRecord(property)) continue;
      const at = `${path}/properties/${name}`;
      const problem = texts(property, at) ?? field(property, at);
      if (problem !== null) return problem;
    }
    return null;
  };
  // What is inside one shown field: a nested object's properties, a list's item properties.
  const field = (node: Record<string, unknown>, path: string): string | null => {
    const hints = isRecord(node['x-emc2']) ? node['x-emc2'] : {};
    if (hints.kind !== undefined) return null;
    if (isRecord(node.properties)) return object(node, path, undefined);
    if (isRecord(node.items) && isRecord(node.items.properties)) {
      if (isRecord(node.items['x-emc2']) && node.items['x-emc2'].kind === 'layer') return null; // the shell draws one picker list
      const item = isRecord(hints.item) ? hints.item : {};
      return object(node.items, `${path}/items`, typeof item.id === 'string' ? item.id : undefined);
    }
    return null;
  };
  return isRecord(schema) ? object(schema, '', undefined) : null;
}
