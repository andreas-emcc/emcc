// SDK 1.14.0 (CR-0068 parts 4 and 5, owner AUM A; ADR-0075): the position kind, its helpers, and
// emc2.heights with the test kit's fake. Latitude differs from longitude throughout (ADR-0007).
import { describe, expect, it } from 'vitest';
import { HEIGHTS, HEIGHTS_MAX_POSITIONS, positionOf, positionShape, positionValue, settingsHintsProblem, settingsTextProblem, type Position, type SettingsSchema } from '../src/index.ts';
import { createFakeContext, createFakeHeightService } from '../src/testing/index.ts';

const num = { type: 'number' } as const;
// mavlink's home: an object, the height optional (default 0)
const HOME: SettingsSchema = {
  type: 'object', 'x-emc2': { kind: 'position' },
  properties: { longitude: { ...num, minimum: -180, maximum: 180 }, latitude: { ...num, minimum: -90, maximum: 90 }, height: { ...num, default: 0 } },
  required: ['longitude', 'latitude'],
};
// map-view-2d's initialCenter: an array of two numbers, no ranges
const CENTER: SettingsSchema = { type: 'array', items: num, minItems: 2, maxItems: 2, 'x-emc2': { kind: 'position' } };
const CENTER_3: SettingsSchema = { type: 'array', items: num, minItems: 2, maxItems: 3, 'x-emc2': { kind: 'position' } };
const MESSAGE = 'kind position is not on an object of {longitude, latitude, height?} numbers or an array of 2 or 3 numbers';

const settings = (field: SettingsSchema) => ({ type: 'object', properties: { field: { title: 'Field', description: 'A field.', ...field } } });

describe('the position kind (SDK 1.14.0)', () => {
  it('is accepted on both shapes', () => {
    expect(positionShape(HOME)).toBe('object');
    expect(positionShape(CENTER)).toBe('array');
    expect(positionShape(CENTER_3)).toBe('array');
    expect(positionShape({ ...HOME, required: ['longitude', 'latitude', 'height'] })).toBe('object');
    expect(positionShape({ ...CENTER, minItems: 3, maxItems: 3 })).toBe('array');
    for (const s of [HOME, CENTER, CENTER_3]) expect(settingsHintsProblem(settings(s)), JSON.stringify(s)).toBeNull();
  });

  it('exempts the properties inside a position field from the texts rule, as every kind', () => {
    expect(settingsTextProblem(settings(HOME))).toBeNull(); // longitude, latitude and height have no title here
    const { 'x-emc2': _kind, ...unmarked } = HOME;
    expect(settingsTextProblem(settings(unmarked))).toMatch(/properties\/longitude: has no title/);
  });

  it('is refused on any other shape, with the CR\'s words', () => {
    const { height: _h, ...noHeight } = HOME.properties!;
    const bad: SettingsSchema[] = [
      { ...HOME, required: ['longitude'] },
      { ...HOME, properties: { ...HOME.properties, name: { type: 'string' } } },
      { ...HOME, properties: { ...noHeight, latitude: { type: 'integer' } } },
      { ...HOME, properties: { longitude: num } },
      { ...HOME, type: ['object', 'null'] },
      { ...CENTER, minItems: 1 },
      { ...CENTER, maxItems: 4 },
      { ...CENTER, minItems: 3, maxItems: 2 },
      { ...CENTER, items: { type: 'string' } },
      { ...CENTER, minItems: undefined },
      { type: 'string', 'x-emc2': { kind: 'position' } },
    ];
    for (const s of bad) {
      expect(positionShape(s), JSON.stringify(s)).toBeNull();
      expect(settingsHintsProblem(settings(s)), JSON.stringify(s)).toContain(MESSAGE);
    }
    expect(settingsHintsProblem(settings({ type: 'string', 'x-emc2': { kind: 'place' as 'position' } }))).toContain('kind is not layer, colour, tls-credential or position');
  });

  it('reads a stored value, longitude first, within the ranges that apply', () => {
    expect(positionOf(HOME, { longitude: 17.31, latitude: 62.39 })).toEqual({ position: [17.31, 62.39], height: null });
    expect(positionOf(HOME, { longitude: 17.31, latitude: 62.39, height: 41.5 })).toEqual({ position: [17.31, 62.39], height: 41.5 });
    expect(positionOf(CENTER, [17.31, 62.39])).toEqual({ position: [17.31, 62.39], height: null });
    expect(positionOf(CENTER_3, [17.31, 62.39, 120])).toEqual({ position: [17.31, 62.39], height: 120 });
    for (const v of [{ latitude: 62.39 }, { longitude: 17.31, latitude: '62' }, { longitude: 17.31, latitude: 62.39, extra: 1 }, { longitude: 181, latitude: 62.39 }, { longitude: 17.31, latitude: 91 }, [17.31, 62.39], null]) {
      expect(positionOf(HOME, v), JSON.stringify(v)).toBeNull();
    }
    for (const v of [[17.31], [17.31, 62.39, 120], [181, 62.39], [17.31, -90.5], [17.31, Number.NaN], { longitude: 17.31, latitude: 62.39 }]) {
      expect(positionOf(CENTER, v), JSON.stringify(v)).toBeNull();
    }
    expect(positionOf({ ...HOME, required: ['longitude', 'latitude', 'height'] }, { longitude: 17.31, latitude: 62.39 })).toBeNull();
    const narrow: SettingsSchema = { ...HOME, properties: { ...HOME.properties, longitude: { ...num, minimum: 10, maximum: 25 } } };
    expect(positionOf(narrow, { longitude: 17.31, latitude: 62.39 })).not.toBeNull();
    expect(positionOf(narrow, { longitude: 9.9, latitude: 62.39 }), 'the schema\'s own bounds').toBeNull();
    expect(positionOf({ ...CENTER, items: { ...num, minimum: -200, maximum: 200 } }, [190, 62.39]), 'the schema\'s bounds replace the default').not.toBeNull();
    const exclusive: SettingsSchema = { ...CENTER_3, items: { ...num, exclusiveMinimum: -100, exclusiveMaximum: 100 } };
    expect(positionOf(exclusive, [17.31, 62.39, 99.9])).not.toBeNull();
    expect(positionOf(exclusive, [17.31, 62.39, 100]), 'an exclusive bound excludes itself').toBeNull();
    expect(positionOf(exclusive, [-100, 62.39])).toBeNull();
  });

  it('writes a value in the schema\'s shape, the height only where it has one', () => {
    expect(positionValue(HOME, 17.31, 62.39)).toEqual({ longitude: 17.31, latitude: 62.39 });
    expect(positionValue(HOME, 17.31, 62.39, 41.5)).toEqual({ longitude: 17.31, latitude: 62.39, height: 41.5 });
    expect(positionValue(HOME, 17.31, 62.39, null)).toEqual({ longitude: 17.31, latitude: 62.39 });
    expect(positionValue(CENTER, 17.31, 62.39, 41.5)).toEqual([17.31, 62.39]);
    expect(positionValue(CENTER_3, 17.31, 62.39, 41.5)).toEqual([17.31, 62.39, 41.5]);
    expect(positionValue(CENTER_3, 17.31, 62.39)).toEqual([17.31, 62.39]);
    const { height: _h, ...noHeight } = HOME.properties!;
    expect(positionValue({ ...HOME, properties: noHeight }, 17.31, 62.39, 41.5)).toEqual({ longitude: 17.31, latitude: 62.39 });
    expect(() => positionValue({ ...CENTER, minItems: 3, maxItems: 3 }, 17.31, 62.39)).toThrow(/needs a height/);
    expect(() => positionValue({ ...HOME, required: ['longitude', 'latitude', 'height'] }, 17.31, 62.39)).toThrow(/needs a height/);
    expect(() => positionValue({ type: 'string' }, 17.31, 62.39)).toThrow(/not a position field/);
    for (const s of [HOME, CENTER, CENTER_3]) expect(positionOf(s, positionValue(s, 17.31, 62.39))?.position).toEqual([17.31, 62.39]);
  });
});

describe('emc2.heights (SDK 1.14.0)', () => {
  it('is the key emc2.heights, one provider, at most 64 positions', () => {
    expect(HEIGHTS.id).toBe('emc2.heights');
    expect(HEIGHTS.cardinality).toBe('one');
    expect(HEIGHTS_MAX_POSITIONS).toBe(64);
  });

  it('the fake answers per position from longitude and latitude, ignores the third number, and rejects as the service does', async () => {
    const service = createFakeHeightService(([lon, lat]) => (lat > 62 ? 100 + 10 * lat - lon : null));
    const ctx = createFakeContext({ uses: ['emc2.heights'] });
    ctx.provideAs(HEIGHTS, service);
    const heights = await ctx.services.get(HEIGHTS);
    const positions: Position[] = [[17.31, 62.39, 5000], [17.31, 61.0]];
    expect(await heights.heightAt(positions)).toEqual([100 + 623.9 - 17.31, null]);
    expect(service.calls).toEqual([positions]);
    await expect(heights.heightAt([])).rejects.toThrow(/1 to 64/);
    await expect(heights.heightAt(Array.from({ length: 65 }, (): Position => [17.31, 62.39]))).rejects.toThrow(/not 65/);
    expect(await heights.heightAt(Array.from({ length: 64 }, (): Position => [17.31, 62.39]))).toHaveLength(64);
    service.fail(true);
    await expect(heights.heightAt([[17.31, 62.39]])).rejects.toThrow(/failed/);
  });
});
