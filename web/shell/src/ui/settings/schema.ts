/**
 * The form the shell makes from a settings schema (ADR-0031 point 2: a plugin's Settings entry shows its settings as a
 * form generated from the JSON Schema it declares; overview 4.11, "Settings"). The server validates
 * every value against the whole schema (JSON Schema 2020-12); the form only has to offer the right
 * inputs. It knows what the plugins' schemas use: objects with properties, yes/no, text, whole
 * numbers and numbers, fixed choices (`enum`), and lists of any of these. Anything else (`oneOf`,
 * `$ref`, a list of types, ...) becomes a JSON text box for that one value, so nothing is out of reach.
 *
 * SDK 1.2.0 (ADR-0037 point 2): an object annotated `"x-emc2": {"kind": "layer"}` on `{id?, name}`
 * is a picked layer (`layer`), and a list of them a set of picked layers (`layers`); `"allowNew":
 * false` offers existing layers only.
 *
 * SDK 1.3.0 (CR-0028 part 5; T-098): a property whose `x-emc2` carries `enabledWhen: {property, in}`
 * is enabled only while that sibling's value is in `in` (an absent sibling counts as its `default`;
 * with neither, it is enabled). One the form cannot use (no such sibling, an empty `in`) is ignored
 * and reported to `unusable` (T-128, owner FH: the entry logs a warning once). It changes no
 * validation: the value stays, is saved and is checked as before.
 *
 * SDK 1.5.0 part 4 (CR-0039 point 8; T-160): `visibleWhen`, of the same shape, hides the field
 * unless the sibling's value is in `in` (the same rules; one the form cannot use shows the field and
 * is reported). A hidden field's value is sent as it is, and ECore drops it before it checks and
 * stores the rest (owner ALR A, M11 C5), so the answer comes back without it; with both, the
 * field is hidden first, then greyed. An object's `if`/`then`/`else`, and an `allOf` made only of
 * them, are validation only: the form shows the object's fields, and the server checks them (A1).
 *
 * SDK 1.8.0 part D, the forms of T-203 part E (owner, this session): each field carries the SDK's
 * {@link fieldHint} (a short hint, the rest behind an info button), {@link fieldWidth} (short fields
 * side by side) and `x-emc2.unit`; each object its {@link formSections} (the unheaded first section,
 * the groups, the nested objects, the advanced groups).
 *
 * SDK 1.10.0 (CR-0056 parts 1 and 2): a group's `presets` come with its {@link FormSection}; a property's
 * `x-emc2.field` is {@link Common.drawn}.
 *
 * SDK 1.11.0 (CR-0060 part 1, owner ALQ A): `enabledWhen` and `visibleWhen` may be `allOf` or `anyOf` of
 * conditions; the SDK's `settingsConditionHolds` decides whether one holds and whether the form can use
 * it at all, as a whole. The note says the condition in words ({@link When.words}).
 */
import {
  fieldHint, fieldWidth, formSections, positionShape, settingsConditionHolds, MAX_CONDITION_DEPTH, MAX_CONDITION_ENTRIES, MIN_CONDITION_ENTRIES,
  type FieldWidth, type FormSection, type PositionShape, type SettingsCondition, type SettingsSchema,
} from '@emc2/plugin-sdk';

export type Json = null | boolean | number | string | readonly Json[] | { readonly [key: string]: Json };
export type JsonObject = { readonly [key: string]: Json };

interface Common {
  readonly label: string;
  readonly description: string | undefined;
  /** The schema's `default`, if any. */
  readonly default: Json | undefined;
  /** Part E: the line under the field (`x-emc2.hint`, or a description of 80 characters or less). */
  readonly hint: string | null;
  /** Part E: the longer text behind the field's info button. */
  readonly more: string | null;
  /** Part E: a short field stands beside others; a full one takes the row. */
  readonly width: FieldWidth;
  /** Part E: `x-emc2.unit`, shown after a number. */
  readonly unit: string | undefined;
  /**
   * SDK 1.10.0 (CR-0056 part 2): `x-emc2.field`, the name of the field the plugin's web part draws in this one's
   * place; without its component, the generated input.
   */
  readonly drawn?: string;
}

export type Field =
  | (Common & { readonly kind: 'object'; readonly properties: readonly Property[]; readonly sections: readonly FormSection[] })
  | (Common & { readonly kind: 'boolean' })
  | (Common & {
    readonly kind: 'text'; readonly minLength?: number; readonly maxLength?: number; readonly pattern?: string;
    /** SDK 1.6.0 (CR-0041 part F): marked `"x-emc2": {"kind": "colour"}`, shown with a colour picker. */
    readonly colour?: true;
    /**
     * SDK 1.9.0 (CR-0048 point 1.3): marked `"x-emc2": {"kind": "tls-credential"}`, the name of a TLS
     * credential ECore has, or empty for the link's own name. A select of the names ECore serves (M9 C3); a text
     * field where they cannot be had.
     */
    readonly credential?: true;
    /** The schema's first string `examples`, for a problem with the pattern in plain words (the MCA's fix 1). */
    readonly example?: string;
  })
  | (Common & { readonly kind: 'number'; readonly integer: boolean; readonly minimum?: number; readonly maximum?: number })
  | (Common & { readonly kind: 'choice'; readonly options: readonly Json[] })
  | (Common & {
    readonly kind: 'list'; readonly item: Field; readonly minItems?: number; readonly maxItems?: number;
    /** Part D point 3: `x-emc2.item.noun`, which names each entry ("Vehicle 2") in place of the list's title. */
    readonly noun?: string;
  })
  | (Common & { readonly kind: 'layer'; readonly allowNew: boolean })
  | (Common & { readonly kind: 'layers'; readonly allowNew: boolean; readonly minItems?: number; readonly maxItems?: number })
  /**
   * SDK 1.14.0 (CR-0068 part 4; ADR-0075; M12 C5): marked `"x-emc2": {"kind": "position"}` on an object of
   * `{longitude, latitude, height?}` numbers or an array of 2 or 3 numbers (`positionShape`); `PositionField.tsx`.
   */
  | (Common & {
    readonly kind: 'position'; readonly shape: PositionShape;
    /** The schema itself, for the SDK's `positionOf` and `positionValue` (its shape and ranges). */
    readonly schema: SettingsSchema;
    /** Whether the shape holds a height: an object's `height`, an array of up to three numbers. */
    readonly height: boolean;
  })
  | (Common & { readonly kind: 'json' });

/** A picked layer as the settings hold it (the SDK's `LayerChoice`): an existing layer's id and name, or a new layer's name only. */
export interface LayerPick {
  readonly id?: string;
  readonly name: string;
}

/** The longest name of a layer (`LayerContent`). */
export const MAX_LAYER_NAME = 256;

/** Whether `value` is a picked layer: `{id?, name}` with strings. */
export function isLayerPick(value: unknown): value is LayerPick {
  return isObject(value) && typeof value.name === 'string' && (value.id === undefined || typeof value.id === 'string')
    && Object.keys(value).every((k) => k === 'id' || k === 'name');
}

/**
 * The items' schema as an item's form shows it (CR-0047 F3), a top-level list's side form and a nested
 * list's entries alike: without the property the list's `item.id` names, which is for the plugin, not
 * for people. The form keeps its value, so a saved item's id goes back unchanged; a new nested item has
 * none, and ECore fills it in.
 */
export function itemFormSchema(list: SettingsSchema): SettingsSchema | undefined {
  const items = list.items;
  const id = list['x-emc2']?.item?.id;
  if (items === undefined || id === undefined || items.properties?.[id] === undefined) return items;
  const properties = Object.fromEntries(Object.entries(items.properties).filter(([key]) => key !== id));
  const required = Array.isArray(items.required) ? (items.required as unknown[]).filter((k) => k !== id) : undefined;
  const ext = items['x-emc2'];
  const groups = ext?.groups?.map((g) => ({ ...g, properties: g.properties.filter((k) => k !== id) }));
  return {
    ...items, properties, ...(required === undefined ? {} : { required }),
    ...(ext === undefined || groups === undefined ? {} : { 'x-emc2': { ...ext, groups } }),
  };
}

/** A list's `x-emc2.item.noun`, when it is a word. */
function itemNoun(s: Record<string, unknown>): string | undefined {
  const ext = s['x-emc2'];
  const item = isObject(ext) ? ext.item : undefined;
  return isObject(item) && typeof item.noun === 'string' && item.noun.trim() !== '' ? item.noun.trim() : undefined;
}

/** The `allowNew` of an object schema annotated as a layer picker; null if it is not one. */
function layerPicker(s: Record<string, unknown>): { readonly allowNew: boolean } | null {
  const ext = s['x-emc2'];
  if (!isObject(ext) || ext.kind !== 'layer') return null;
  return { allowNew: ext.allowNew !== false };
}

export interface Property {
  readonly name: string;
  readonly required: boolean;
  readonly field: Field;
  /** SDK 1.3.0: enabled only while its condition holds ({@link isEnabled}). */
  readonly enabledWhen?: When;
  /** SDK 1.5.0 part 4: shown only while its condition holds ({@link isVisible}). */
  readonly visibleWhen?: When;
}

/** A usable `enabledWhen` or `visibleWhen`: one sibling's value (SDK 1.3.0), or `allOf` or `anyOf` of conditions (SDK 1.11.0). */
export interface When {
  readonly condition: SettingsCondition;
  /** The schemas of the field and its siblings, for `settingsConditionHolds`. */
  readonly siblings: Readonly<Record<string, SettingsSchema>>;
  /** The field's own property. */
  readonly self: string;
  /** The condition in words, with the siblings' labels: "Mode is udp", "Mode is tcp-client or (Mode is udp and Direction is out)". */
  readonly words: string;
  /** The siblings it names, each once, in order. */
  readonly properties: readonly string[];
}

/** Told of an `x-emc2.enabledWhen` or `visibleWhen` the form cannot use: where it is in the schema (a JSON Pointer), and why. */
export type Unusable = (path: string, problem: string) => void;

type WhenKey = 'enabledWhen' | 'visibleWhen';

/**
 * `x-emc2.enabledWhen` or `visibleWhen` of `schema`, if the form can use it among `siblings` (the
 * object's properties); a string saying why not; or undefined when there is none.
 */
function whenOf(key: WhenKey, name: string, schema: unknown, siblings: Record<string, unknown>): When | string | undefined {
  const ext = isObject(schema) ? schema['x-emc2'] : undefined;
  if (!isObject(ext) || !(key in ext)) return undefined;
  const condition = ext[key];
  const schemas = siblings as Readonly<Record<string, SettingsSchema>>;
  if (settingsConditionHolds(condition, {}, schemas, name) === null) return whyNot(condition, name, siblings);
  const usable = condition as SettingsCondition;
  return { condition: usable, siblings: schemas, self: name, words: wordsOf(usable, siblings), properties: [...new Set(namedIn(usable))] };
}

const compoundOf = (c: Record<string, unknown>) => (['allOf', 'anyOf'] as const).find((k) => Object.hasOwn(c, k));

/**
 * Why the form cannot use `condition`, for the warning: a leaf's reason, or the first entry of a compound
 * that cannot be used alone, by its place ("anyOf/1: …"); else what a compound needs.
 */
function whyNot(condition: unknown, name: string, siblings: Record<string, unknown>): string {
  if (!isObject(condition)) return 'it is not an object';
  const compound = compoundOf(condition);
  if (compound !== undefined) {
    const entries = condition[compound];
    if (Array.isArray(entries)) {
      for (const [i, entry] of entries.entries()) {
        if (settingsConditionHolds(entry, {}, siblings as Readonly<Record<string, SettingsSchema>>, name) === null) {
          return `${compound}/${String(i)}: ${whyNot(entry, name, siblings)}`;
        }
      }
    }
    return `its ${compound} needs ${String(MIN_CONDITION_ENTRIES)} to ${String(MAX_CONDITION_ENTRIES)} conditions and nothing beside it, `
      + `nested at most ${String(MAX_CONDITION_DEPTH)} levels`;
  }
  if (typeof condition.property !== 'string') return 'its "property" is not a string';
  if (condition.property === name) return 'it names the field itself';
  if (!isObject(Object.hasOwn(siblings, condition.property) ? siblings[condition.property] : undefined)) return `there is no field "${condition.property}" beside it`;
  if (!Array.isArray(condition.in) || condition.in.length === 0) return 'its "in" holds no strings, numbers or booleans';
  if (condition.in.some((v) => !['string', 'number', 'boolean'].includes(typeof v))) return 'its "in" holds a value that is not a string, number or boolean';
  if (Object.keys(condition).some((k) => k !== 'property' && k !== 'in')) return 'it has a key other than "property" and "in"';
  return 'it is not a condition the form can use';
}

const isLeaf = (c: SettingsCondition): c is Extract<SettingsCondition, { readonly property: string }> => 'property' in c;
const entriesOf = (c: SettingsCondition): readonly SettingsCondition[] => ('allOf' in c ? c.allOf : 'anyOf' in c ? c.anyOf : []);

/** The siblings a usable condition names, in order, with repeats. */
function namedIn(c: SettingsCondition): string[] {
  return isLeaf(c) ? [c.property] : entriesOf(c).flatMap(namedIn);
}

/**
 * A usable condition in words: "Direction is in or both"; an `allOf`'s parts joined by "and", an
 * `anyOf`'s by "or", a nested compound in brackets, and so is a leaf of several values inside an `allOf`.
 */
function wordsOf(c: SettingsCondition, siblings: Record<string, unknown>): string {
  if (isLeaf(c)) {
    const sibling = siblings[c.property];
    const label = (isObject(sibling) ? str(sibling.title) : undefined) ?? labelOf(c.property);
    const values = c.in.map((v) => (typeof v === 'string' ? v : JSON.stringify(v)));
    const listed = values.length === 1 ? values[0] : `${values.slice(0, -1).join(', ')} or ${values.at(-1) ?? ''}`;
    return `${label} is ${listed ?? ''}`;
  }
  const all = 'allOf' in c;
  return entriesOf(c).map((e) => {
    const words = wordsOf(e, siblings);
    return !isLeaf(e) || (all && e.in.length > 1) ? `(${words})` : words;
  }).join(all ? ' and ' : ' or ');
}

/** Whether `when` holds in `value`, the object that holds the field and its siblings; true without one. */
function holds(when: When | undefined, value: JsonObject): boolean {
  return when === undefined || settingsConditionHolds(when.condition, value, when.siblings, when.self) !== false;
}

/** Whether `property` is enabled in `value`, the object that holds it and its sibling (SDK 1.3.0, `enabledWhen`). */
export function isEnabled(property: Property, value: JsonObject): boolean {
  return holds(property.enabledWhen, value);
}

/** Whether `property` is shown in `value`, the object that holds it and its sibling (SDK 1.5.0 part 4, `visibleWhen`). */
export function isVisible(property: Property, value: JsonObject): boolean {
  return holds(property.visibleWhen, value);
}

/** Keywords the form cannot show as inputs: a schema with one of them gets a JSON text box. */
const UNSUPPORTED = [
  '$ref', '$dynamicRef', 'oneOf', 'anyOf', 'allOf', 'not', 'if', 'then', 'else', 'const',
  'patternProperties', 'dependentSchemas', 'dependentRequired', 'prefixItems', 'contains',
];

const isObject = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null && !Array.isArray(value);

const CONDITIONAL = ['if', 'then', 'else'];
/** Only `if`, `then` and `else`, each a schema: a condition the server checks and the form leaves to it. */
const onlyConditional = (s: unknown) => isObject(s) && Object.keys(s).length > 0 && Object.keys(s).every((k) => CONDITIONAL.includes(k));

/**
 * Whether `s` uses a keyword the form cannot show. SDK 1.5.0 part 4 (A1): an object's `if`/`then`/
 * `else`, and an `allOf` made only of such conditions, are validation only and do not count.
 */
function unsupported(s: Record<string, unknown>): boolean {
  const isObjectSchema = s.type === 'object' || (s.type === undefined && isObject(s.properties));
  return UNSUPPORTED.some((k) => {
    if (!(k in s)) return false;
    if (!isObjectSchema) return true;
    if (CONDITIONAL.includes(k)) return !isObject(s[k]);
    return k !== 'allOf' || !Array.isArray(s.allOf) || s.allOf.length === 0 || !s.allOf.every(onlyConditional);
  });
}
const num = (value: unknown): number | undefined => (typeof value === 'number' ? value : undefined);
const str = (value: unknown): string | undefined => (typeof value === 'string' ? value : undefined);

/** "upstreamTimeoutSeconds" → "Upstream timeout seconds". */
export function labelOf(name: string): string {
  const words = name.replace(/([a-z0-9])([A-Z])/g, '$1 $2').replace(/[_-]+/g, ' ').trim().toLowerCase();
  return words === '' ? name : words.charAt(0).toUpperCase() + words.slice(1);
}

/** The line under a TLS credential field without a hint of its own. */
export const CREDENTIAL_HINT = "A TLS credential on the server; \"(the link's name)\" uses the one named as the link.";

/**
 * The field for `schema`, labelled `label` unless the schema has a `title`. `unusable` hears of
 * each `enabledWhen` and `visibleWhen` the form cannot use, at `path`, this schema's place in the whole.
 */
export function fieldOf(schema: unknown, label: string, unusable?: Unusable, path = ''): Field {
  const s = isObject(schema) ? schema : {};
  const help = fieldHint(s);
  const ext = isObject(s['x-emc2']) ? s['x-emc2'] : {};
  const common: Common = {
    label: str(s.title) ?? label,
    description: str(s.description),
    default: s.default as Json | undefined,
    hint: help.hint ?? (ext.kind === 'tls-credential' ? CREDENTIAL_HINT : null),
    more: help.more,
    width: fieldWidth(s),
    unit: str(ext.unit),
    ...optional('drawn', str(ext.field)),
  };
  if (!isObject(schema) || unsupported(s)) return { ...common, kind: 'json' };
  const shape = ext.kind === 'position' ? positionShape(s) : null;
  if (shape !== null) {
    const height = shape === 'object' ? isObject(s.properties) && Object.hasOwn(s.properties, 'height') : s.maxItems === 3;
    return { ...common, kind: 'position', shape, schema: s, height };
  }
  if (Array.isArray(s.enum)) {
    return s.enum.every((o) => o === null || ['string', 'number', 'boolean'].includes(typeof o))
      ? { ...common, kind: 'choice', options: s.enum as Json[] }
      : { ...common, kind: 'json' };
  }
  const type = s.type ?? (isObject(s.properties) ? 'object' : undefined);
  switch (type) {
    case 'object': {
      const picker = layerPicker(s);
      if (picker !== null) return { ...common, kind: 'layer', allowNew: picker.allowNew };
      if (!isObject(s.properties)) return { ...common, kind: 'json' };
      const required = Array.isArray(s.required) ? s.required : [];
      const siblings = s.properties;
      const properties = Object.entries(siblings).map(([name, sub]): Property => {
        const at = below(below(path, 'properties'), name);
        const when = whenOf('enabledWhen', name, sub, siblings);
        if (typeof when === 'string') unusable?.(`${at}/x-emc2/enabledWhen`, when);
        const shown = whenOf('visibleWhen', name, sub, siblings);
        if (typeof shown === 'string') unusable?.(`${at}/x-emc2/visibleWhen`, shown);
        const field = fieldOf(sub, labelOf(name), unusable, at);
        return {
          name, required: required.includes(name), field,
          ...(when === undefined || typeof when === 'string' ? {} : { enabledWhen: when }),
          ...(shown === undefined || typeof shown === 'string' ? {} : { visibleWhen: shown }),
        };
      });
      return { ...common, kind: 'object', properties, sections: formSections(s) };
    }
    case 'array': {
      if (!isObject(s.items)) return { ...common, kind: 'json' };
      const picker = (s.items.type ?? 'object') === 'object' && !unsupported(s.items)
        ? layerPicker(s.items) : null;
      if (picker !== null) {
        return {
          ...common, kind: 'layers', allowNew: picker.allowNew,
          ...optional('minItems', num(s.minItems)), ...optional('maxItems', num(s.maxItems)),
        };
      }
      return {
        // A nested list's entries hide the item id too (the UDA's find in MAVLink's vehicles)
        ...common, kind: 'list', item: fieldOf(itemFormSchema(s), common.label, unusable, `${path}/items`),
        ...optional('noun', itemNoun(s)),
        ...optional('minItems', num(s.minItems)), ...optional('maxItems', num(s.maxItems)),
      };
    }
    case 'boolean':
      return { ...common, kind: 'boolean' };
    case 'string':
      return {
        ...common, kind: 'text',
        ...optional('minLength', num(s.minLength)), ...optional('maxLength', num(s.maxLength)), ...optional('pattern', str(s.pattern)),
        ...optional('example', Array.isArray(s.examples) ? str(s.examples[0]) : undefined),
        ...(isObject(s['x-emc2']) && s['x-emc2'].kind === 'colour' ? { colour: true as const } : {}),
        ...(isObject(s['x-emc2']) && s['x-emc2'].kind === 'tls-credential' ? { credential: true as const } : {}),
      };
    case 'integer':
    case 'number':
      return {
        ...common, kind: 'number', integer: type === 'integer',
        ...optional('minimum', num(s.minimum)), ...optional('maximum', num(s.maximum)),
      };
    default:
      return { ...common, kind: 'json' };
  }
}

function optional<K extends string, V>(key: K, value: V | undefined): { [P in K]?: V } {
  return (value === undefined ? {} : { [key]: value }) as { [P in K]?: V };
}

/**
 * A new value for `field`, e.g. for a list item just added: its default, else an empty value; an
 * object gets its properties' defaults and empty values for its required properties.
 */
export function emptyOf(field: Field): Json {
  if (field.default !== undefined) return field.default;
  switch (field.kind) {
    case 'object': {
      const value: Record<string, Json> = {};
      for (const p of field.properties) {
        if (p.field.default !== undefined || p.required) value[p.name] = emptyOf(p.field);
      }
      return value;
    }
    case 'boolean': return false;
    case 'text': return '';
    case 'number': return field.minimum !== undefined && field.minimum > 0 ? field.minimum : 0;
    case 'choice': return field.options[0] ?? null;
    case 'list': return [];
    case 'layer': return null; // none picked yet: a required one says so
    case 'layers': return [];
    case 'position': return null; // none yet: a required one says so
    case 'json': return null;
  }
}

/** A JSON Pointer one step below `pointer` (RFC 6901). */
export function below(pointer: string, step: string | number): string {
  return `${pointer}/${String(step).replace(/~/g, '~0').replace(/\//g, '~1')}`;
}

const isList = (value: Json | undefined): value is readonly Json[] => Array.isArray(value);

/** The value at `pointer` (RFC 6901) in `value`; undefined where there is none. */
export function valueAt(value: Json | undefined, pointer: string): Json | undefined {
  if (pointer === '') return value;
  let at: Json | undefined = value;
  for (const raw of pointer.slice(1).split('/')) {
    const step = raw.replace(/~1/g, '/').replace(/~0/g, '~');
    if (isList(at)) at = /^(0|[1-9]\d*)$/.test(step) ? at[Number(step)] : undefined;
    else if (isObject(at)) at = Object.hasOwn(at, step) ? at[step] : undefined;
    else return undefined;
  }
  return at;
}

/** Whether two JSON values are equal; the order of an object's members does not count. */
/**
 * T-203 part C (findings S1): how many values differ between `a` and `b`: each leaf value that
 * differs counts one, and so does a list item or a property that only one of them has.
 */
export function changedValues(a: unknown, b: unknown): number {
  if (Array.isArray(a) && Array.isArray(b)) {
    let n = Math.abs(a.length - b.length);
    for (let i = 0; i < Math.min(a.length, b.length); i++) n += changedValues(a[i], b[i]);
    return n;
  }
  if (isObject(a) && isObject(b)) {
    let n = 0;
    for (const key of new Set([...Object.keys(a), ...Object.keys(b)])) {
      n += key in a && key in b ? changedValues(a[key], b[key]) : 1;
    }
    return n;
  }
  return sameJson(a, b) ? 0 : 1;
}

export function sameJson(a: unknown, b: unknown): boolean {
  if (a === b) return true;
  if (Array.isArray(a)) return Array.isArray(b) && a.length === b.length && a.every((x, i) => sameJson(x, b[i]));
  if (isObject(a) && isObject(b)) {
    const keys = Object.keys(a).filter((k) => a[k] !== undefined);
    return keys.length === Object.keys(b).filter((k) => b[k] !== undefined).length && keys.every((k) => sameJson(a[k], b[k]));
  }
  return false;
}

const NUMBER = /^[-+]?(\d+(\.\d*)?|\.\d+)([eE][-+]?\d+)?$/;

/** The number typed, or why it is not one; empty text is "not set". */
export function readNumber(text: string, integer: boolean): { readonly value: number | undefined; readonly problem: string | null } {
  const t = text.trim();
  if (t === '') return { value: undefined, problem: null };
  const n = Number(t);
  if (!NUMBER.test(t) || !Number.isFinite(n)) return { value: undefined, problem: 'Not a number.' };
  if (integer && !Number.isInteger(n)) return { value: undefined, problem: 'Not a whole number.' };
  return { value: n, problem: null };
}
