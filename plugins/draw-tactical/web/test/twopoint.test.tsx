// Areas of two points (M11 RC3; owner ATG A): the catalogue gives a rectangle by two sides, a rectangular target by its
// centre and its orientation, a mine cluster by two corners and a circle by its centre and a point on it the kind `area`,
// exactly two points and the geometry `LineString`. The map view's polygon needs three distinct points, so these are drawn
// as a line of their two points (the preview is still the graphic) and stored as the catalogue says.
import { act, fireEvent, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { ChangeRequest, GraphicCatalogEntry, GraphicRenderRequest, GraphicRendering, Geometry, Position } from '@emc2/plugin-sdk';
import { createFakeSymbolService, FAKE_GRAPHICS } from '@emc2/plugin-sdk/testing';
import { drawKindOf } from '../src/graphics.ts';
import { samplePoints, THUMB_EXTENT } from '../src/thumb.ts';
import { buttonOf, chooseGraphic, clickTool, editGraphic, finishDrawing, inputOf, openBrowser, pressPlaceThatCannotStart, settle, showGraphicsPanel, toolButton } from './harness.tsx';
import { FakeServer, graphicObject, layer } from './fakeServer.ts';

const [BOUNDARY] = FAKE_GRAPHICS as readonly [GraphicCatalogEntry];

/** A catalogue entry of the kind symbology gives these: `area`, exactly two points, a `LineString`. */
function twoPointArea(name: string, entity: string, points: readonly string[], requiredModifiers: GraphicCatalogEntry['requiredModifiers'] = []): GraphicCatalogEntry {
  return { ...BOUNDARY, entity, name, path: ['Control Measure', 'Maneuver Areas'], kind: 'area', geometry: 'LineString', minPoints: 2, maxPoints: 2, points, requiredModifiers, allowedModifiers: requiredModifiers, echelon: false };
}

/** The rules the owner could not place: one entry for each family of symbology's two-point areas. */
const FAMILIES = {
  rectangular: twoPointArea('No Fire Area, Rectangular', '910001', ['the middle of one side', 'the middle of the opposite side'], ['distances']),
  target: twoPointArea('Rectangular Target - Single Target', '910002', ['the centre', 'the orientation of the rectangle'], ['distances']),
  cluster: twoPointArea('Mine Cluster', '910003', ['one corner', 'the opposite corner']),
  circle: twoPointArea('Occupy', '910004', ['the centre', 'a point on the circle, where it starts; it sets the radius']),
} as const;
const THREE_OR_MORE: GraphicCatalogEntry = { ...BOUNDARY, entity: '910005', name: 'Assembly Area', path: ['Control Measure', 'Maneuver Areas'], kind: 'area', geometry: 'Polygon', minPoints: 3, maxPoints: null, points: ['a corner'], echelon: false };
const EXTRA = [...Object.values(FAMILIES), THREE_OR_MORE];

/** The fake symbology service with these graphics in its catalogue; it draws one black line through the points. */
function symbolsWithAreas() {
  const base = createFakeSymbolService();
  return {
    ...base,
    graphicCatalog: (standard: Parameters<typeof base.graphicCatalog>[0]) => Promise.resolve(standard === 'APP-6D' ? [...FAKE_GRAPHICS, ...EXTRA] : []),
    renderGraphic: async (request: GraphicRenderRequest): Promise<GraphicRendering> => {
      const entry = EXTRA.find((e) => e.symbolSet === request.sidc.slice(4, 6) && e.entity === request.sidc.slice(10, 16));
      if (entry === undefined) return base.renderGraphic(request);
      const n = request.points.length;
      if (n < entry.minPoints || (entry.maxPoints !== null && n > entry.maxPoints)) return { ok: false, reason: `${entry.name} takes ${String(entry.minPoints)} points` };
      return { ok: true, lines: [{ coordinates: new Float64Array(request.points.flatMap((p) => [p[0], p[1]])), color: '#000000', width: 2 }], fills: [], labels: [] };
    },
  };
}

function setup() {
  const ops = layer('Operations', 1);
  const server = new FakeServer([ops], ['core.general']);
  return { server, ops, symbols: symbolsWithAreas() };
}

type Create = Extract<ChangeRequest, { readonly operation: 'create' }>;
const created = (server: FakeServer): Create[] => server.requests.filter((r): r is Create => r.operation === 'create');
const updates = (server: FakeServer): ChangeRequest[] => server.requests.filter((r) => r.operation === 'update');

/** Finds a graphic of "All graphics" by a search, as a user would, and chooses it. */
async function findAndChoose(name: string): Promise<void> {
  fireEvent.change(screen.getByLabelText('Find a graphic'), { target: { value: name } });
  await settle();
  await chooseGraphic(name);
}

/** Two opposite points: the longitude and the latitude of each differ, so a swapped pair cannot pass. */
const TWO: Geometry = { type: 'LineString', coordinates: [[16.5, 58.6], [18.07, 59.33]] };

describe('how the map view draws a graphic', () => {
  it('is a polygon for an area of three points or more and a line for everything else, a two-point area included', () => {
    expect(drawKindOf({ kind: 'area', maxPoints: null })).toBe('polygon');
    expect(drawKindOf({ kind: 'area', maxPoints: 3 })).toBe('polygon');
    expect(drawKindOf({ kind: 'area', maxPoints: 50 })).toBe('polygon');
    expect(drawKindOf({ kind: 'area', maxPoints: 2 })).toBe('line');
    expect(drawKindOf({ kind: 'area', maxPoints: 1 })).toBe('line');
    for (const kind of ['line', 'arrow', 'points'] as const) expect(drawKindOf({ kind, maxPoints: null })).toBe('line');
  });
});

describe('placing an area of two points (owner ATG A)', () => {
  it.each([
    ['a rectangle by two sides (RECTANGULAR1)', FAMILIES.rectangular, { distances: [4000] }],
    ['a rectangular target (RECTANGULAR3)', FAMILIES.target, { distances: [1500] }],
    ['a mine cluster by two corners (AREA13)', FAMILIES.cluster, undefined],
    ['a circle by its centre and a point on it (AREA6, 15, 16 and 19)', FAMILIES.circle, undefined],
  ] as const)('%s is drawn as a line, two points, and stored as a LineString', async (_family, entry, modifiers) => {
    const { server, ops, symbols } = setup();
    const browser = await openBrowser(server, { symbols });
    const panel = await showGraphicsPanel(browser);
    await findAndChoose(entry.name);
    if (modifiers !== undefined) {
      await pressPlaceThatCannotStart(browser); // the required distances are still missing
      fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: String(modifiers.distances[0]) } });
    }
    expect(toolButton().disabled).toBe(false);
    await clickTool();

    // The map view's polygon needs three distinct points and drops a drawing of two: a line it is.
    expect(browser.map.runningInteraction).toBe('draw:line');
    expect(browser.map.drawCalls.map((c) => c.kind)).toEqual(['line']);
    expect(browser.map.drawCalls[0]?.graphic?.sidc.slice(10, 16)).toBe(entry.entity);

    await finishDrawing(browser, TWO);
    expect(created(server)).toHaveLength(1);
    expect(created(server)[0]?.data).toMatchObject({
      type: 'core.multipoint',
      layerId: ops.id,
      geometry: { type: 'LineString', coordinates: [[16.5, 58.6], [18.07, 59.33]] },
      symbol: { standard: 'APP-6D', ...(modifiers === undefined ? {} : { modifiers }) },
    });
    expect(browser.ctx.notifications.filter((n) => n.severity === 'error')).toEqual([]);
    expect(browser.map.runningInteraction).toBe('draw:line'); // the tool stays on for the next one
  });

  it('still draws an area of three points or more as a polygon and stores it closed', async () => {
    const { server, symbols } = setup();
    const browser = await openBrowser(server, { symbols });
    await showGraphicsPanel(browser);
    await findAndChoose(THREE_OR_MORE.name);
    await clickTool();
    expect(browser.map.runningInteraction).toBe('draw:polygon');
    const ring: Position[] = [[16.5, 58.6], [17.4, 58.6], [17.4, 59.1], [16.5, 59.1], [16.5, 58.6]];
    await finishDrawing(browser, { type: 'Polygon', coordinates: [ring] });
    expect(created(server)[0]?.data).toMatchObject({ geometry: { type: 'Polygon', coordinates: [ring] } });
  });

  it('refuses a drawing that is not a line for it, and tells the user', async () => {
    const { server, symbols } = setup();
    const browser = await openBrowser(server, { symbols });
    await showGraphicsPanel(browser);
    await findAndChoose(FAMILIES.cluster.name);
    await clickTool();
    await finishDrawing(browser, { type: 'Polygon', coordinates: [[[16.5, 58.6], [17.4, 58.6], [17.4, 59.1], [16.5, 58.6]]] });
    expect(created(server)).toHaveLength(0);
    expect(browser.ctx.notifications.some((n) => /returned a Polygon for Mine Cluster/.test(n.message))).toBe(true);
  });
});

describe('the tile of an area of two points', () => {
  it('is drawn through two opposite corners, so the service accepts it', async () => {
    const { server, symbols } = setup();
    const points = samplePoints(FAMILIES.cluster);
    expect(points).toHaveLength(2);
    // more than half the view apart in longitude and in latitude (a rectangle by its corners has width and height), not one point above the other
    expect(Math.abs((points?.[1]?.[0] ?? 0) - (points?.[0]?.[0] ?? 0))).toBeGreaterThan(THUMB_EXTENT[2]);
    expect(Math.abs((points?.[1]?.[1] ?? 0) - (points?.[0]?.[1] ?? 0))).toBeGreaterThan(THUMB_EXTENT[3]);
    // A circle by its centre and a point on it: the middle and a point beside it, not two corners (which drew a sliver of a huge circle).
    expect(samplePoints(FAMILIES.circle)).toEqual([[0, 0], [expect.any(Number), 0]]);
    expect((samplePoints(FAMILIES.circle)?.[1]?.[0] ?? 0)).toBeGreaterThan(0);
    const browser = await openBrowser(server, { symbols });
    await showGraphicsPanel(browser);
    fireEvent.change(screen.getByLabelText('Find a graphic'), { target: { value: 'Mine Cluster' } });
    await settle();
    expect(screen.getByRole('option', { name: 'Mine Cluster' }).querySelector('svg.draw-tactical-thumb-picture')).not.toBeNull();
  });
});

describe('Reshape and drag of a graphic of two points', () => {

  function seeded() {
    const { server, ops, symbols } = setup();
    // 10 0 3 25 0 0 00 <entity> 0000: the fake service's own composition for a friendly, present graphic.
    const sidc = symbols.compose({ standard: 'APP-6D', standardIdentity: '3', symbolSet: '25', status: '0', hqTaskForceDummy: '0', echelonMobility: '00', entity: FAMILIES.cluster.entity });
    const graphic = server.seed(graphicObject(ops.id, { geometry: TWO, symbol: { standard: 'APP-6D', sidc } }));
    return { server, symbols, graphic };
  }

  it('Reshape asks the map view to edit it, and stores the two moved points as a LineString', async () => {
    const { server, symbols, graphic } = seeded();
    const browser = await openBrowser(server, { symbols });
    const panel = await editGraphic(browser, graphic.id);
    fireEvent.click(buttonOf(panel, 'Reshape'));
    await settle();
    expect(browser.map.runningInteraction).toBe('edit');
    const moved: Geometry = { type: 'LineString', coordinates: [[16.9, 58.7], [18.4, 59.5]] };
    await finishDrawing(browser, moved);
    expect(updates(server)).toHaveLength(1);
    expect(server.objects.get(graphic.id)?.geometry).toEqual(moved);
    expect(browser.ctx.notifications.filter((n) => n.severity === 'error')).toEqual([]);
  });

  it('a reshape that gives three points is refused: it takes exactly 2', async () => {
    const { server, symbols, graphic } = seeded();
    const browser = await openBrowser(server, { symbols });
    const panel = await editGraphic(browser, graphic.id);
    fireEvent.click(buttonOf(panel, 'Reshape'));
    await settle();
    await finishDrawing(browser, { type: 'LineString', coordinates: [[16.9, 58.7], [18.4, 59.5], [18.9, 59.9]] });
    expect(updates(server)).toHaveLength(0);
    expect(browser.ctx.notifications.some((n) => /takes exactly 2 points, not 3/.test(n.message))).toBe(true);
  });

  it('dragging moves both points by the same difference', async () => {
    const { server, symbols, graphic } = seeded();
    const browser = await openBrowser(server, { symbols });
    act(() => {
      browser.map.selection.set([graphic.id]);
    });
    await settle();
    expect(browser.map.runningInteraction).toBe('dragObject');
    act(() => {
      browser.map.completeInteraction([18.5, 59.6]); // the first point 16.5, 58.6 moves by +2, +1
    });
    await settle();
    expect(server.objects.get(graphic.id)?.geometry).toEqual({ type: 'LineString', coordinates: [[18.5, 59.6], [20.07, 60.33]] });
  });
});
