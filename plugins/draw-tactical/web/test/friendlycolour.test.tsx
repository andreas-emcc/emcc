// The friendly colour of the user's display settings (SDK 1.9.0; owner YE B, PQ5 A) in the Graphics tiles: every
// picture request carries it, and the tiles are drawn again when the user changes it, not when anything else does.
import { screen } from '@testing-library/react';
import { act } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { FRIENDLY_GRAPHIC_BLUE } from '@emc2/plugin-sdk';
import type { GraphicRendering, GraphicRenderRequest } from '@emc2/plugin-sdk';
import { createFakeSymbolService } from '@emc2/plugin-sdk/testing';
import { openBrowser, settle, showGraphicsPanel } from './harness.tsx';
import { FakeServer, layer } from './fakeServer.ts';

/** The fake service, like the real one: friendly graphics are painted in the colour the request names; every request is kept. */
function paintingSymbols() {
  const base = createFakeSymbolService();
  const requests: GraphicRenderRequest[] = [];
  const symbols = {
    ...base,
    renderGraphic: async (request: GraphicRenderRequest): Promise<GraphicRendering> => {
      requests.push(request);
      const answer = await base.renderGraphic(request);
      return answer.ok ? { ...answer, lines: answer.lines.map((line) => ({ ...line, color: request.friendlyColour === 'blue' ? FRIENDLY_GRAPHIC_BLUE : '#000000' })) } : answer;
    },
  };
  return { symbols, requests };
}

const stroke = (name: string): string | null | undefined =>
  screen.getByRole('option', { name }).querySelector('svg.draw-tactical-thumb-picture path[fill="none"]')?.getAttribute('stroke');

function setup() {
  const server = new FakeServer([layer('Operations', 1)], ['core.general']);
  return { server, ...paintingSymbols() };
}

describe('the friendly colour in the Graphics tiles', () => {
  it('every picture request carries it: black when the user chose none', async () => {
    const { server, symbols, requests } = setup();
    const browser = await openBrowser(server, { symbols });
    await showGraphicsPanel(browser);
    expect(requests.length).toBeGreaterThan(0);
    expect(requests.map((r) => r.friendlyColour)).toEqual(requests.map(() => 'black'));
    expect(stroke('Boundary')).toBe('#000000');
  });

  it('starts in the colour the user has chosen already', async () => {
    const { server, symbols, requests } = setup();
    const browser = await openBrowser(server, { symbols, display: { friendlyGraphicColour: 'blue' } });
    await showGraphicsPanel(browser);
    expect(requests.map((r) => r.friendlyColour)).toEqual(requests.map(() => 'blue'));
    expect(stroke('Boundary')).toBe(FRIENDLY_GRAPHIC_BLUE);
  });

  it('draws the tiles again when the colour changes, once per graphic, and shows the new colour', async () => {
    const { server, symbols, requests } = setup();
    const browser = await openBrowser(server, { symbols });
    await showGraphicsPanel(browser);
    const before = requests.length;
    expect(stroke('Phase Line')).toBe('#000000');
    act(() => {
      browser.ctx.setDisplay({ friendlyGraphicColour: 'blue' });
    });
    await settle();
    const asked = requests.slice(before);
    expect(asked).toHaveLength(before); // every tile that was drawn is asked once more
    expect(asked.map((r) => r.friendlyColour)).toEqual(asked.map(() => 'blue'));
    expect(stroke('Phase Line')).toBe(FRIENDLY_GRAPHIC_BLUE);
    expect(stroke('Boundary')).toBe(FRIENDLY_GRAPHIC_BLUE);
    // Back to black: the pictures of that colour are remembered, so nothing is asked for again.
    const afterBlue = requests.length;
    act(() => {
      browser.ctx.setDisplay({ friendlyGraphicColour: 'black' });
    });
    await settle();
    expect(requests).toHaveLength(afterBlue);
    expect(stroke('Phase Line')).toBe('#000000');
  });

  it('does not draw the tiles again for another display setting', async () => {
    const { server, symbols, requests } = setup();
    const browser = await openBrowser(server, { symbols });
    await showGraphicsPanel(browser);
    const before = requests.length;
    act(() => {
      browser.ctx.setDisplay({ symbolSize: 48 });
    });
    await settle();
    expect(requests).toHaveLength(before);
    // Also while the colour is blue: the other setting is the only change.
    act(() => {
      browser.ctx.setDisplay({ friendlyGraphicColour: 'blue' });
    });
    await settle();
    const inBlue = requests.length;
    act(() => {
      browser.ctx.setDisplay({ symbolSize: 64 });
    });
    await settle();
    expect(requests).toHaveLength(inBlue);
  });

  it('keeps the old picture until the picture of the new colour comes', async () => {
    const { server, symbols } = setup();
    const released: (() => void)[] = [];
    let hold = false;
    const slow = {
      ...symbols,
      renderGraphic: async (request: GraphicRenderRequest): Promise<GraphicRendering> => {
        if (hold) {
          await new Promise<void>((resolve) => {
            released.push(resolve);
          });
        }
        return symbols.renderGraphic(request);
      },
    };
    const browser = await openBrowser(server, { symbols: slow });
    await showGraphicsPanel(browser);
    expect(stroke('Phase Line')).toBe('#000000');
    // The new colour's answer is on its way: the tile still shows the black picture, not its icon.
    hold = true;
    act(() => {
      browser.ctx.setDisplay({ friendlyGraphicColour: 'blue' });
    });
    await settle();
    expect(released.length).toBeGreaterThan(0);
    expect(stroke('Phase Line')).toBe('#000000');
    // It comes: the blue picture replaces it.
    hold = false;
    act(() => {
      for (const release of released) release();
    });
    await settle();
    expect(stroke('Phase Line')).toBe(FRIENDLY_GRAPHIC_BLUE);
  });

  it('keeps the picture a tile has when the renderer gives nothing for the new colour', async () => {
    const { server, symbols } = setup();
    let failing = false;
    const flaky = {
      ...symbols,
      renderGraphic: (request: GraphicRenderRequest): Promise<GraphicRendering> => (failing ? Promise.reject(new Error('not ready')) : symbols.renderGraphic(request)),
    };
    const browser = await openBrowser(server, { symbols: flaky, display: { friendlyGraphicColour: 'blue' } });
    await showGraphicsPanel(browser);
    expect(stroke('Phase Line')).toBe(FRIENDLY_GRAPHIC_BLUE);
    failing = true;
    act(() => {
      browser.ctx.setDisplay({ friendlyGraphicColour: 'black' });
    });
    await settle();
    // Black was never drawn and cannot be now: the blue picture stays, not the kind's icon.
    expect(stroke('Phase Line')).toBe(FRIENDLY_GRAPHIC_BLUE);
  });
});
