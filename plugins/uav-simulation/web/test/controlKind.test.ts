// Criterion 46 (M11, brief section 12.2): the camera-control kind's whole schema, as ECore checks it
// (JSON Schema 2020-12). The server part's test kit checks only a subset of the keywords (no oneOf,
// pattern, format or prefixItems), so the cases that need them are here.
import { Ajv2020 } from 'ajv/dist/2020.js';
import addFormatsModule from 'ajv-formats';
import { describe, expect, it } from 'vitest';
import manifest from '../../plugin.json' with { type: 'json' };

// ajv-formats is CommonJS; its default export arrives wrapped under ESM.
const addFormats = (addFormatsModule as unknown as { default?: typeof addFormatsModule }).default ?? addFormatsModule;

const kind = manifest.channelKinds.find((k) => k.name === 'camera-control');
// strictRequired off: the oneOf branches name members that the top level's properties define, as JSON Schema allows.
const ajv = new Ajv2020({ strict: true, strictRequired: false, allErrors: true });
addFormats(ajv);
const valid = ajv.compile(kind?.payload ?? {});

const ANGLES = { time: '2026-12-07T10:15:30.040Z', pointing: { azimuth: 90, depression: 30, relativeTo: 'vehicle' }, fieldOfView: { horizontal: 12.5 } };
const LOOK_AT = { time: '2026-12-07T10:15:31.040Z', lookAt: [17.31, 62.41, 0], fieldOfView: { horizontal: 12.5 } };

describe('the camera-control kind (criterion 46)', () => {
  it('is declared once, with an object schema that refuses unknown members', () => {
    expect(kind?.title).toBe('Camera control');
    expect(kind?.payload.additionalProperties).toBe(false);
  });

  it("passes both of section 12.2's examples", () => {
    expect(valid(ANGLES), JSON.stringify(valid.errors)).toBe(true);
    expect(valid(LOOK_AT), JSON.stringify(valid.errors)).toBe(true);
    expect(valid({ ...ANGLES, pointing: { azimuth: 0, depression: 0, relativeTo: 'north' } })).toBe(true);
  });

  it('refuses both pointing and lookAt, neither, a depression of 91, relativeTo east and an unknown member', () => {
    const bad: Record<string, unknown> = {
      both: { ...ANGLES, lookAt: LOOK_AT.lookAt },
      neither: { time: ANGLES.time, fieldOfView: ANGLES.fieldOfView },
      depression91: { ...ANGLES, pointing: { ...ANGLES.pointing, depression: 91 } },
      east: { ...ANGLES, pointing: { ...ANGLES.pointing, relativeTo: 'east' } },
      unknown: { ...ANGLES, zoom: 2 },
      unknownInPointing: { ...ANGLES, pointing: { ...ANGLES.pointing, roll: 0 } },
    };
    for (const [name, payload] of Object.entries(bad)) expect(valid(payload), name).toBe(false);
  });

  it("refuses values outside section 12.2's limits, and a time without milliseconds or not in UTC", () => {
    const bad: Record<string, unknown> = {
      azimuth360: { ...ANGLES, pointing: { ...ANGLES.pointing, azimuth: 360 } },
      azimuthNegative: { ...ANGLES, pointing: { ...ANGLES.pointing, azimuth: -1 } },
      partialPointing: { ...ANGLES, pointing: { azimuth: 90, depression: 30 } },
      fov0: { ...ANGLES, fieldOfView: { horizontal: 0 } },
      fov121: { ...ANGLES, fieldOfView: { horizontal: 121 } },
      noFov: { time: ANGLES.time, pointing: ANGLES.pointing },
      noTime: { pointing: ANGLES.pointing, fieldOfView: ANGLES.fieldOfView },
      seconds: { ...ANGLES, time: '2026-12-07T10:15:30Z' },
      offset: { ...ANGLES, time: '2026-12-07T10:15:30.040+01:00' },
      notADate: { ...ANGLES, time: '2026-13-07T10:15:30.040Z' },
      lookAtLatOutside: { ...LOOK_AT, lookAt: [17.31, 91, 0] },
      lookAtLonLatSwapped: { ...LOOK_AT, lookAt: [62.41, 97.31, 0] },
      lookAtHigh: { ...LOOK_AT, lookAt: [17.31, 62.41, 10001] },
      lookAtTwo: { ...LOOK_AT, lookAt: [17.31, 62.41] },
      lookAtFour: { ...LOOK_AT, lookAt: [17.31, 62.41, 0, 0] },
    };
    for (const [name, payload] of Object.entries(bad)) expect(valid(payload), name).toBe(false);
  });
});
