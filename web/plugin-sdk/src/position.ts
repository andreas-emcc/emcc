/**
 * SDK 1.14.0 (CR-0068 part 4; ADR-0075 points 1 and 2): a position in a plugin's settings, marked
 * `x-emc2.kind: "position"`, on one of two shapes:
 * - an object of the numbers `longitude` and `latitude` (both required) and an optional `height`
 *   (`mavlink`'s `home`);
 * - an array of two or three numbers, longitude first (`map-view-2d`'s `initialCenter`).
 *
 * The shell's settings form draws one field for it (the text box through `emc2.coordinates`, "Map
 * centre", "Selected object", "Pick on map", "Height from the terrain"). These helpers read and
 * write the value in the schema's shape, so the form, the annotation check and the tests agree.
 * Longitude first, always (ADR-0007).
 *
 * @example
 * const schema = { type: 'array', items: { type: 'number' }, minItems: 2, maxItems: 2, 'x-emc2': { kind: 'position' } };
 * positionShape(schema);                          // 'array'
 * positionOf(schema, [17.31, 62.39]);             // { position: [17.31, 62.39], height: null }
 * positionValue(schema, 17.31, 62.39);            // [17.31, 62.39]
 */
import type { JsonValue, Position } from './model.ts';
import type { SettingsSchema } from './settings-form.ts';

/** The two shapes a position field may have. */
export type PositionShape = 'object' | 'array';

const isRecord = (v: unknown): v is Record<string, unknown> => v !== null && typeof v === 'object' && !Array.isArray(v);
const typesOf = (schema: unknown): readonly string[] => {
  if (!isRecord(schema)) return [];
  const t = schema.type;
  return typeof t === 'string' ? [t] : Array.isArray(t) ? (t as string[]) : [];
};
const isNumberSchema = (schema: unknown): boolean => {
  const t = typesOf(schema);
  return t.length === 1 && t[0] === 'number';
};

/**
 * The shape of a position field's schema, or `null` when it is neither: an object of exactly
 * `longitude` and `latitude` (both in `required`) and optionally `height`, each `type: number`; or
 * an array of `type: number` items with `minItems` and `maxItems` each 2 or 3, `minItems` ≤ `maxItems`.
 */
export function positionShape(schema: SettingsSchema): PositionShape | null {
  const types = typesOf(schema);
  if (types.length !== 1) return null;
  if (types[0] === 'object') {
    const properties = isRecord(schema.properties) ? schema.properties : {};
    const names = Object.keys(properties);
    if (!names.includes('longitude') || !names.includes('latitude') || names.some((n) => n !== 'longitude' && n !== 'latitude' && n !== 'height')) return null;
    if (!names.every((n) => isNumberSchema(properties[n]))) return null;
    const required = Array.isArray(schema.required) ? (schema.required as unknown[]) : [];
    return required.includes('longitude') && required.includes('latitude') ? 'object' : null;
  }
  if (types[0] === 'array') {
    const { minItems, maxItems } = schema;
    if (!isNumberSchema(schema.items)) return null;
    if ((minItems !== 2 && minItems !== 3) || (maxItems !== 2 && maxItems !== 3) || minItems > maxItems) return null;
    return 'array';
  }
  return null;
}

/** Whether `n` lies within the schema's bounds, or within `[min, max]` where the schema gives none. */
function within(schema: unknown, n: number, fallback: readonly [number, number] | null): boolean {
  const s = isRecord(schema) ? schema : {};
  const num = (k: string) => (typeof s[k] === 'number' ? (s[k] as number) : undefined);
  const [minimum, maximum, exclusiveMinimum, exclusiveMaximum] = [num('minimum'), num('maximum'), num('exclusiveMinimum'), num('exclusiveMaximum')];
  const bounded = minimum !== undefined || maximum !== undefined || exclusiveMinimum !== undefined || exclusiveMaximum !== undefined;
  if (!bounded) return fallback === null || (n >= fallback[0] && n <= fallback[1]);
  return (minimum === undefined || n >= minimum) && (maximum === undefined || n <= maximum)
    && (exclusiveMinimum === undefined || n > exclusiveMinimum) && (exclusiveMaximum === undefined || n < exclusiveMaximum);
}

const LONGITUDE: readonly [number, number] = [-180, 180];
const LATITUDE: readonly [number, number] = [-90, 90];

/**
 * Reads a stored value of a position field: its longitude and latitude, and its height or `null`
 * where it has none; `null` for a value that does not fit the shape or the ranges. The schema's
 * `minimum` and `maximum` (also exclusive) apply where it gives them; where it gives none, longitude
 * is kept within −180 to 180 and latitude within −90 to 90 (ADR-0075 point 1), and a height has no
 * range.
 */
export function positionOf(schema: SettingsSchema, value: unknown): { readonly position: Position; readonly height: number | null } | null {
  const shape = positionShape(schema);
  const finite = (v: unknown): v is number => typeof v === 'number' && Number.isFinite(v);
  if (shape === 'object') {
    if (!isRecord(value)) return null;
    const properties = (schema.properties ?? {}) as Readonly<Record<string, unknown>>;
    if (Object.keys(value).some((k) => !Object.hasOwn(properties, k))) return null;
    const { longitude, latitude, height } = value;
    if (!finite(longitude) || !finite(latitude) || (height !== undefined && !finite(height))) return null;
    if (height === undefined && Array.isArray(schema.required) && (schema.required as unknown[]).includes('height')) return null;
    if (!within(properties.longitude, longitude, LONGITUDE) || !within(properties.latitude, latitude, LATITUDE)) return null;
    if (height !== undefined && !within(properties.height, height, null)) return null;
    return { position: [longitude, latitude], height: height ?? null };
  }
  if (shape === 'array') {
    if (!Array.isArray(value) || value.length < (schema.minItems as number) || value.length > (schema.maxItems as number) || !value.every(finite)) return null;
    const [longitude, latitude, height] = value as number[];
    if (!within(schema.items, longitude!, LONGITUDE) || !within(schema.items, latitude!, LATITUDE)) return null;
    if (height !== undefined && !within(schema.items, height, null)) return null;
    return { position: [longitude!, latitude!], height: height ?? null };
  }
  return null;
}

/**
 * Writes a position as the schema's shape stores it, longitude first. `height` is written only where
 * the shape has it (an object's `height` property, an array of up to three numbers), and left out
 * when it is `undefined` or `null`. It does not check the ranges: read it back with
 * {@link positionOf} to check.
 *
 * @throws Error if the schema is not a position field's, or its shape requires a height (`height`
 *     in an object's `required`, an array's `minItems` 3) and none is given
 */
export function positionValue(schema: SettingsSchema, longitude: number, latitude: number, height?: number | null): JsonValue {
  const shape = positionShape(schema);
  const has = height !== undefined && height !== null;
  if (shape === 'object') {
    const withHeight = isRecord(schema.properties) && Object.hasOwn(schema.properties, 'height');
    if (!has && Array.isArray(schema.required) && (schema.required as unknown[]).includes('height')) throw new Error('this position needs a height');
    return withHeight && has ? { longitude, latitude, height } : { longitude, latitude };
  }
  if (shape === 'array') {
    if (!has && schema.minItems === 3) throw new Error('this position needs a height');
    return schema.maxItems === 3 && has ? [longitude, latitude, height] : [longitude, latitude];
  }
  throw new Error('not a position field: x-emc2.kind position needs an object of {longitude, latitude, height?} numbers or an array of 2 or 3 numbers');
}
