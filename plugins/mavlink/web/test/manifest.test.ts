import { describe, expect, it } from 'vitest';
import { positionOf, positionShape, settingsHintsProblem, settingsTextProblem, type SettingsSchema } from '@emc2/plugin-sdk';
import { manifestProblem } from '@emc2/plugin-sdk/build';
import manifest from '../../plugin.json' with { type: 'json' };

/**
 * The manifest guard (SDK 1.9.0, CR-0048 point 1; ADR-0060 point 2; D3). Keep it when you copy the
 * template: the manifest is valid against the data model's schema, every setting the form shows has a `title` and a `description`, every group a
 * `description`, and the `x-emc2` hints have the shape the SDK documents. ECore and the shell do not
 * check the texts, so this test is where a missing one is found.
 */
describe('the manifest', () => {
  it('is valid against the plugin manifest schema', () => {
    expect(manifestProblem(manifest)).toBeNull();
  });

  it('explains every setting and group (the texts rule)', () => {
    expect(settingsTextProblem(manifest.settings)).toBeNull();
  });

  it('has well-formed settings hints', () => {
    expect(settingsHintsProblem(manifest.settings)).toBeNull();
  });
});

/** The vehicle's `home` schema: `links[].vehicles[].home`. */
function homeSchema(): SettingsSchema {
  const settings = manifest.settings as unknown as {
    properties: { links: { items: { properties: { vehicles: { items: { properties: { home: SettingsSchema } } } } } } };
  };
  return settings.properties.links.items.properties.vehicles.items.properties.home;
}

/** M11's `home` schema as it shipped (the brief's section 9: the mark is an annotation, the shape unchanged). */
const M11_HOME = {
  title: 'Home',
  description:
    'Where the vehicle stands until it flies, and returns to: WGS84 longitude and latitude, and the height above the ellipsoid in metres. The ground is flat at this height.',
  type: 'object',
  additionalProperties: false,
  required: ['longitude', 'latitude'],
  properties: {
    longitude: { title: 'Longitude', description: 'Degrees east, -180 to 180.', type: 'number', minimum: -180, maximum: 180 },
    latitude: { title: 'Latitude', description: 'Degrees north, -90 to 90.', type: 'number', minimum: -90, maximum: 90 },
    height: { title: 'Height', description: 'Metres above the ellipsoid (HAE), -1000 to 10000.', type: 'number', minimum: -1000, maximum: 10000, default: 0 },
  },
};

describe('criterion 41 (M12): home is a position field', () => {
  it('is marked position, and is otherwise M11\'s schema, so stored M11 homes stay valid', () => {
    const { ['x-emc2']: mark, ...rest } = homeSchema() as Record<string, unknown>;
    expect(mark).toEqual({ kind: 'position' });
    expect(rest).toEqual(M11_HOME);
    expect(manifest.sdkVersion).toBe('^1.14.0');
  });

  it('has the object shape', () => {
    expect(positionShape(homeSchema())).toBe('object');
  });

  it('reads a stored M11 home unchanged (latitude ≠ longitude)', () => {
    expect(positionOf(homeSchema(), { longitude: 17.3069, latitude: 62.3908, height: 12 })).toEqual({
      position: [17.3069, 62.3908],
      height: 12,
    });
    expect(positionOf(homeSchema(), { longitude: 17.3069, latitude: 62.3908 })).toEqual({ position: [17.3069, 62.3908], height: null });
  });
});
