import { type FetchResult, type Geometry, type MapObject, type Position, type Uuid } from '@emc2/plugin-sdk';
import { createFakeMapView } from '@emc2/plugin-sdk/testing';
import { describe, expect, it } from 'vitest';
import { decimalText, geometryCentre, parseDecimal, selectedPosition, storedLine, type PositionServices } from './position.ts';

// A point where latitude is not longitude (ADR-0075's tests; CLAUDE.md section 4): Östersund
const HERE: Position = [14.636812, 63.179202];

describe('the position field\'s decimal degrees (ADR-0075 point 2: without the coordinates plugin)', () => {
  it('writes and reads them, longitude first, round trip at a point where latitude is not longitude', () => {
    expect(decimalText(HERE)).toBe('14.636812, 63.179202');
    expect(parseDecimal(decimalText(HERE))).toEqual({ position: HERE });
    expect(storedLine(HERE)).toBe('Longitude 14.636812°, latitude 63.179202° (WGS84)');
  });

  it('reads two numbers separated by a comma, a semicolon or spaces, with signs', () => {
    expect(parseDecimal('14.6,63.2')).toEqual({ position: [14.6, 63.2] });
    expect(parseDecimal('  -71.06  42.36 ')).toEqual({ position: [-71.06, 42.36] });
    expect(parseDecimal('+14.6 ; -63.2')).toEqual({ position: [14.6, -63.2] });
    expect(parseDecimal('.5, 63')).toEqual({ position: [0.5, 63] });
  });

  it('says how to write them for anything else; the ranges are the field\'s check, not this one\'s', () => {
    for (const text of ['', '14.6', '14.6, 63.2, 100', '63°10\'45"N 14°38\'12"E', '33VWL 12345 67890', '14,6 63,2', 'x, y']) {
      expect(parseDecimal(text), text).toEqual({ error: 'Write the longitude and the latitude in decimal degrees, longitude first, e.g. 17.312, 62.391.' });
    }
    expect(parseDecimal('200, 95')).toEqual({ position: [200, 95] });
  });
});

describe('an object\'s position for "Selected object" (ADR-0075 point 2; A2)', () => {
  const at = (geometry: Geometry) => geometryCentre(geometry);

  it('is a point\'s own, and a circle\'s, an ellipse\'s and an arc band\'s centre', () => {
    expect(at({ type: 'Point', coordinates: [14.6, 63.2, 300] })).toEqual([14.6, 63.2]);
    expect(at({ type: 'Circle', center: [14.6, 63.2], radius: 500 })).toEqual([14.6, 63.2]);
    expect(at({ type: 'Ellipse', center: [14.6, 63.2], semiMajorAxis: 9, semiMinorAxis: 3, rotation: 40 })).toEqual([14.6, 63.2]);
    expect(at({ type: 'ArcBand', center: [14.6, 63.2], innerRadius: 0, outerRadius: 9, startBearing: 0, endBearing: 90 })).toEqual([14.6, 63.2]);
  });

  it('is the centre of the box around a line\'s, a corridor\'s, points\' or a polygon\'s outer ring\'s positions', () => {
    expect(at({ type: 'LineString', coordinates: [[14, 63], [16, 64], [15, 62]] })).toEqual([15, 63]);
    expect(at({ type: 'Corridor', coordinates: [[14, 63], [16, 65]], width: 100 })).toEqual([15, 64]);
    expect(at({ type: 'MultiPoint', coordinates: [[10, 60], [12, 61]] })).toEqual([11, 60.5]);
    expect(at({ type: 'Polygon', coordinates: [[[14, 63], [18, 63], [18, 65], [14, 65], [14, 63]], [[15, 64], [16, 64], [16, 64.5], [15, 64]]] }))
      .toEqual([16, 64]);
  });

  it('takes the narrower box across the antimeridian', () => {
    expect(at({ type: 'LineString', coordinates: [[179, -17], [-179, -18]] })).toEqual([180, -17.5]);
    expect(at({ type: 'LineString', coordinates: [[178, 10], [-176, 12]] })).toEqual([-179, 11]);
    expect(at({ type: 'LineString', coordinates: [[-10, 0], [10, 0]] })).toEqual([0, 0]);
  });

  const object = (id: Uuid, geometry: Geometry) => ({ id, geometry } as unknown as MapObject);
  const services = (selected: readonly Uuid[], found: readonly MapObject[] | null): PositionServices => {
    const map = createFakeMapView();
    map.selection.set(selected);
    return {
      coordinates: () => Promise.resolve(null),
      heights: () => Promise.resolve(null),
      mapView: () => Promise.resolve(found === null ? null : map),
      objects: (ids): Promise<FetchResult> => Promise.resolve({ found: (found ?? []).filter((o) => ids.includes(o.id)), missing: [] }),
      mapSeen: () => true,
      pick: () => Promise.resolve(null),
    };
  };

  it('is the one selected object\'s; none, several, a deleted one and no map are said', async () => {
    const a = 'a0000000-0000-7000-8000-000000000001' as Uuid;
    const b = 'b0000000-0000-7000-8000-000000000002' as Uuid;
    expect(await selectedPosition(services([a], [object(a, { type: 'Point', coordinates: HERE })]))).toEqual({ position: HERE });
    expect(await selectedPosition(services([], []))).toEqual({ why: 'No object is selected on the map.' });
    expect(await selectedPosition(services([a, b], []))).toEqual({ why: '2 objects are selected on the map: select one.' });
    expect(await selectedPosition(services([a], []))).toEqual({ why: 'The selected object no longer exists.' });
    expect(await selectedPosition(services([a], null))).toEqual({ why: 'No map: there is no selection to take.' });
  });
});
