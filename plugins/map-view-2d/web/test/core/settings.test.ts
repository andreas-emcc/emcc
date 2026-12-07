import { describe, expect, it } from 'vitest';
import type { JsonValue } from '@emc2/plugin-sdk';
import manifest from '../../../plugin.json' with { type: 'json' };
import { DEFAULT_SETTINGS, objectBudget, readSettings } from '../../src/core/settings.ts';

const defaults = (): Record<string, JsonValue> =>
  Object.fromEntries(Object.entries(manifest.settings.properties).map(([name, schema]) => [name, schema.default as JsonValue]));

describe('settings', () => {
  it('the code defaults equal the manifest defaults', () => {
    expect(DEFAULT_SETTINGS).toEqual(defaults());
  });

  it('reads the manifest defaults without problems', () => {
    const { settings, problems } = readSettings(defaults());
    expect(problems).toEqual([]);
    expect(settings).toEqual(DEFAULT_SETTINGS);
  });

  it('takes the defaults for missing settings, silently', () => {
    expect(readSettings({})).toEqual({ settings: DEFAULT_SETTINGS, problems: [] });
  });

  it('replaces a bad value by its default and reports it', () => {
    const { settings, problems } = readSettings({ textThreshold: 200_000, updateCadenceMs: 10, initialCenter: [62, 95], initialZoom: 'far' });
    expect(settings.textThreshold).toBe(2000);
    expect(settings.updateCadenceMs).toBe(1000);
    expect(settings.initialCenter).toEqual([15, 62]);
    expect(settings.initialZoom).toBe(5);
    expect(problems).toHaveLength(4);
    expect(problems[0]).toContain('initialCenter');
  });

  it('has the defaults: EPSG:4326 second (M10), EPSG:3031, the preferred backgrounds and both object budgets', () => {
    expect(DEFAULT_SETTINGS.projections.map((p) => p.code)).toEqual(['EPSG:3857', 'EPSG:4326', 'EPSG:3413', 'EPSG:3031']);
    expect(DEFAULT_SETTINGS.preferredBackgrounds).toEqual(['OpenStreetMap', 'Natural Earth']);
    expect([DEFAULT_SETTINGS.softwareBudget, DEFAULT_SETTINGS.hardwareBudget]).toEqual([10_000, 100_000]);
  });

  it('criterion 109 (M10, Q14 B): with no saved list the four defaults are offered in order; a list an admin saved stays as it is, and 4326 is never added to it', () => {
    expect(readSettings({}).settings.projections.map((p) => p.code)).toEqual(['EPSG:3857', 'EPSG:4326', 'EPSG:3413', 'EPSG:3031']);
    const saved = DEFAULT_SETTINGS.projections.filter((p) => p.code !== 'EPSG:4326') as unknown as JsonValue; // what an installation saved before M10
    const { settings, problems } = readSettings({ projections: saved });
    expect(problems).toEqual([]);
    expect(settings.projections.map((p) => p.code)).toEqual(['EPSG:3857', 'EPSG:3413', 'EPSG:3031']);
    expect(readSettings({ projections: [DEFAULT_SETTINGS.projections[0]] as unknown as JsonValue }).settings.projections.map((p) => p.code)).toEqual(['EPSG:3857']);
    // The entry an admin copies to add it by hand (the manual): proj4 text and both extents.
    const wgs84 = DEFAULT_SETTINGS.projections.find((p) => p.code === 'EPSG:4326');
    expect(wgs84).toEqual({ code: 'EPSG:4326', proj4: '+proj=longlat +datum=WGS84 +no_defs', extent: [-180, -90, 180, 90], worldExtent: [-180, -90, 180, 90] });
    expect(readSettings({ projections: [DEFAULT_SETTINGS.projections[0], wgs84] as unknown as JsonValue }).settings.projections.map((p) => p.code)).toEqual(['EPSG:3857', 'EPSG:4326']);
  });

  it('reads the preferred backgrounds, and refuses a list that is not names', () => {
    expect(readSettings({ preferredBackgrounds: ['Natural Earth'] }).settings.preferredBackgrounds).toEqual(['Natural Earth']);
    expect(readSettings({ preferredBackgrounds: [] }).settings.preferredBackgrounds).toEqual([]);
    for (const bad of ['OpenStreetMap', ['OpenStreetMap', 3], [''], Array.from({ length: 51 }, () => 'x')] as JsonValue[]) {
      const { settings, problems } = readSettings({ preferredBackgrounds: bad });
      expect(settings.preferredBackgrounds).toEqual(DEFAULT_SETTINGS.preferredBackgrounds);
      expect(problems[0]).toContain('preferredBackgrounds');
    }
  });

  it('takes the object budget of the rendering mode (brief function 12)', () => {
    const settings = readSettings({ softwareBudget: 5000, hardwareBudget: 50_000 }).settings;
    expect(objectBudget(settings, 'hardware')).toBe(50_000);
    expect(objectBudget(settings, 'software')).toBe(5000);
    expect(objectBudget(settings, 'none')).toBe(5000);
    expect(readSettings({ hardwareBudget: 0 }).problems[0]).toContain('hardwareBudget');
  });

  it('never accepts a cadence fast enough to block the page (below 250 ms)', () => {
    expect(readSettings({ updateCadenceMs: 249 }).settings.updateCadenceMs).toBe(1000);
    expect(readSettings({ updateCadenceMs: 250 }).settings.updateCadenceMs).toBe(250);
  });

  it('leaves out a bad projection and keeps the others', () => {
    const [mercator] = DEFAULT_SETTINGS.projections;
    const { settings, problems } = readSettings({
      projections: [mercator as unknown as JsonValue, { code: 'EPSG:9999', proj4: '+proj=stere', extent: [1, 1, 0, 0], worldExtent: [-180, 30, 180, 90] }],
    });
    expect(settings.projections.map((p) => p.code)).toEqual(['EPSG:3857']);
    expect(problems).toEqual(['setting projections[1] is ignored: extent must be [minX, minY, maxX, maxY] with min < max']);
  });

  it('falls back to the first projection when the initial one is not configured', () => {
    const { settings, problems } = readSettings({ initialProjection: 'EPSG:32633' });
    expect(settings.initialProjection).toBe('EPSG:3857');
    expect(problems).toHaveLength(1);
  });
});
