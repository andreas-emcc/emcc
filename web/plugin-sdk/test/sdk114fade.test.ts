// SDK 1.14.0 (CR-0065 part 2, owner ARI A): an off stepped fade may be stored as { on: false }
// alone (data model 1.14.0's $defs/steppedFade). steppedFadeOf already gives no fade for it, so the
// code does not change; this pins that, and that { on: true } alone is still no fade.
import { describe, expect, it } from 'vitest';
import { steppedFadeOf, withSteppedFades, type DataType } from '../src/index.ts';

const ON = { on: true, fromSeconds: 10, stepPercent: 5, invisibleAtSeconds: 100 };

const DETECTION_TYPE: DataType = {
  id: 'gmti.detection', name: 'GMTI detection', declaredBy: 'gmti', manual: false, fadeSetting: '/detectionFade',
  defaults: { expiresAfterSeconds: 60, fadeWhenExpired: true, removeAfterExpirySeconds: 120 },
  behaviour: { expiresAfterSeconds: 60, fadeWhenExpired: true, removeAfterExpirySeconds: 120 },
};

describe('SDK 1.14.0: an off stepped fade without its three fields', () => {
  it('gives no fade for { on: false } alone, and none for { on: true } alone', () => {
    expect(steppedFadeOf({ on: false })).toBeUndefined();
    expect(steppedFadeOf({ on: true })).toBeUndefined();
    expect(steppedFadeOf(ON)).toEqual({ fromSeconds: 10, stepPercent: 5, invisibleAtSeconds: 100 });
  });
  it('drops a type\'s fade when its plugin\'s setting is stored as { on: false }', () => {
    const [faded] = withSteppedFades([DETECTION_TYPE], () => ({ detectionFade: ON }));
    expect(faded?.fade).toBeDefined();
    const [off] = withSteppedFades([faded as DataType], () => ({ detectionFade: { on: false } }));
    expect(off !== undefined && 'fade' in off).toBe(false);
    expect(off?.fadeSetting).toBe('/detectionFade');
  });
});
