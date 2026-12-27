// Why a graphic cannot be placed, said where the user looks (M12; owner ATF A): a Circular Target's radius (AM) or a
// Rectangular Target's AM and AN were empty, the Place button was disabled, and the reason was only in its tooltip. Now
// the panel says it in text beside the button (the Notice at the top, the foot's status). The tooltip stays. An empty
// required field is not marked as an error (UXA, 2026-12-12): its label says "(required)", only a real fault is marked.
// The amplifier lists' rows, buttons and remove buttons are named by the value ("Distance 1", "Add distance").
import { act, fireEvent, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import type { GraphicCatalogEntry } from '@emc2/plugin-sdk';
import { createFakeSymbolService, createFakeUser, FAKE_GRAPHICS } from '@emc2/plugin-sdk/testing';
import type { GraphicsState } from '../src/controller.ts';
import { placeReason } from '../src/GraphicsPanel.tsx';
import { chooseGraphic, clickTool, inputOf, openBrowser, pressPlaceThatCannotStart, settle, showGraphicsPanel, toolButton } from './harness.tsx';
import { FakeServer, layer } from './fakeServer.ts';

const FAN = FAKE_GRAPHICS.find((g) => g.name.startsWith('Weapon/Sensor')) as GraphicCatalogEntry;

/** The graphics of the owner's report: a circle by its radius, a rectangle by its two lengths, and the target with the radius only. */
const CIRCULAR_TARGET: GraphicCatalogEntry = { ...FAN, entity: '920001', name: 'Circular Target', requiredModifiers: ['distances'], allowedModifiers: ['distances'] };
const RECTANGULAR_TARGET: GraphicCatalogEntry = { ...FAN, entity: '920002', name: 'Rectangular Target', requiredModifiers: ['distances', 'azimuths'], allowedModifiers: ['distances', 'azimuths'] };
const NAMED_AREA: GraphicCatalogEntry = { ...FAN, entity: '920003', name: 'Named Area', requiredModifiers: ['uniqueDesignation'], allowedModifiers: ['uniqueDesignation'] };
const EXTRA = [CIRCULAR_TARGET, RECTANGULAR_TARGET, NAMED_AREA];

function symbolsWithTargets() {
  const base = createFakeSymbolService();
  return {
    ...base,
    graphicCatalog: (standard: Parameters<typeof base.graphicCatalog>[0]) => Promise.resolve(standard === 'APP-6D' ? [...FAKE_GRAPHICS, ...EXTRA] : []),
  };
}
function setup(options: Parameters<typeof openBrowser>[1] = {}, ops = layer('Operations', 1)) {
  const server = new FakeServer([ops], ['core.general']);
  return openBrowser(server, { symbols: symbolsWithTargets(), ...options });
}

async function findAndChoose(name: string): Promise<void> {
  fireEvent.change(screen.getByLabelText('Find a graphic'), { target: { value: name } });
  await settle();
  await chooseGraphic(name);
}

/** The foot's status, beside the button that is pinned at the bottom of the panel. */
function footStatus(): HTMLElement | null {
  return within(screen.getByRole('group', { name: 'Panel actions' })).queryByRole('status');
}

/** The Notice at the top of the panel that says why, not counting the foot or the hint. */
function topReasons(text: RegExp): HTMLElement[] {
  return screen.getAllByText(text).filter((e) => e.closest('.emc2-notice') !== null);
}

describe('the reason is text beside the Place button', () => {
  it('a Circular Target without its radius says so at the top and in the foot, does not mark the field as an error, and keeps the tooltip', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Circular Target');
    expect(toolButton().title).toBe('Fill in the amplifiers first: distances (Required)'); // the tooltip is kept
    const text = 'Fill in before placing: AM Distances (metres): required';
    expect(topReasons(/^Fill in before placing/)).toHaveLength(1);
    expect(topReasons(/^Fill in before placing/)[0]?.textContent).toBe(text);
    expect(footStatus()?.textContent).toBe(text);
    // The empty required field is not an error (UXA, 2026-12-12): no mark, no "Required" under it. It is a required
    // field by its legend, and the reason is the text above.
    const radius = inputOf(panel, 'Distance 1');
    expect(radius.getAttribute('aria-invalid')).toBeNull();
    expect(within(panel.container).queryByText('Required')).toBeNull();
    expect(within(panel.container).getByText('AM Distances (metres) (required)')).toBeTruthy();

    // The radius is typed: the text and the block go, together.
    fireEvent.change(radius, { target: { value: '2500' } });
    expect(toolButton().disabled).toBe(false);
    expect(screen.queryByText(/^Fill in before placing/)).toBeNull();
    expect(footStatus()).toBeNull();
    expect(radius.getAttribute('aria-invalid')).toBeNull();
    expect(within(panel.container).queryByText('Required')).toBeNull();
  });

  it('a Rectangular Target names both AM and AN, and each goes as it is filled', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Rectangular Target');
    expect(footStatus()?.textContent).toBe('Fill in before placing: AM Distances (metres): required; AN Azimuths (degrees): required');
    expect(inputOf(panel, 'Distance 1').getAttribute('aria-invalid')).toBeNull();
    expect(inputOf(panel, 'Azimuth 1').getAttribute('aria-invalid')).toBeNull();
    expect(within(panel.container).queryByText('Required')).toBeNull();

    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '800' } });
    expect(footStatus()?.textContent).toBe('Fill in before placing: AN Azimuths (degrees): required');
    expect(inputOf(panel, 'Distance 1').getAttribute('aria-invalid')).toBeNull();

    fireEvent.change(inputOf(panel, 'Azimuth 1'), { target: { value: '45' } });
    expect(footStatus()).toBeNull();
    expect(toolButton().disabled).toBe(false);
  });

  it('an entry that is not a number is the reason too, with the field error its own text', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Circular Target');
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: 'far' } });
    expect(footStatus()?.textContent).toBe('Fill in before placing: AM Distances (metres): Enter numbers only, one per line');
    expect(within(panel.container).getByText('Enter numbers only, one per line')).toBeTruthy();
    expect(inputOf(panel, 'Distance 1').getAttribute('aria-invalid')).toBe('true'); // a real fault is marked at once
    await pressPlaceThatCannotStart(browser);
  });

  it('a graphic with no required amplifier shows no reason and no mark, and places', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await chooseGraphic('Boundary');
    expect(toolButton().disabled).toBe(false);
    expect(footStatus()).toBeNull();
    expect(screen.queryByText(/^Fill in before placing/)).toBeNull();
    expect(within(panel.container).queryByText('Required')).toBeNull();
    for (const field of within(panel.container).getAllByRole('textbox')) expect(field.getAttribute('aria-invalid')).toBeNull();
    await clickTool();
    expect(browser.map.runningInteraction).toBe('draw:line');
    // While the tool runs there is nothing to say.
    expect(footStatus()).toBeNull();
  });

  it('says to choose a graphic first before one is chosen', async () => {
    const browser = await setup();
    await showGraphicsPanel(browser);
    expect(toolButton().disabled).toBe(true);
    expect(footStatus()?.textContent).toBe('Choose a graphic first');
    await chooseGraphic('Boundary');
    expect(footStatus()).toBeNull();
  });

  it('without an active layer the hint is said once at the top and once in the foot, and the missing amplifier goes before it', async () => {
    const browser = await setup({ activeLayer: null });
    await showGraphicsPanel(browser);
    await chooseGraphic('Boundary');
    const hint = footStatus()?.textContent ?? '';
    expect(hint).not.toBe('');
    expect(screen.getAllByText(hint)).toHaveLength(2); // the warning at the top, the status in the foot: no third line
    await findAndChoose('Circular Target');
    expect(footStatus()?.textContent).toBe('Fill in before placing: AM Distances (metres): required'); // the tooltip's order
    expect(screen.getAllByText(hint)).toHaveLength(1); // the hint stays at the top
  });

  it('a required text amplifier is named the same way and not marked as an error', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Named Area');
    expect(footStatus()?.textContent).toBe('Fill in before placing: T Unique designation 1: required');
    expect(inputOf(panel, 'T Unique designation 1 (required)').getAttribute('aria-invalid')).toBeNull();
    expect(within(panel.container).queryByText('Required')).toBeNull();
    fireEvent.change(inputOf(panel, 'T Unique designation 1 (required)'), { target: { value: 'Alpha' } });
    expect(footStatus()).toBeNull();
    expect(toolButton().disabled).toBe(false);
  });

  it('keeps the tooltip in its order: a missing amplifier before the no-layer hint', async () => {
    const browser = await setup({ activeLayer: null });
    await showGraphicsPanel(browser);
    await findAndChoose('Circular Target');
    expect(toolButton().title).toBe('Fill in the amplifiers first: distances (Required)');
  });

  it('a locked active layer says so as text, and not what to fill in', async () => {
    const browser = await setup({}, { ...layer('Operations', 1), locked: true });
    await showGraphicsPanel(browser);
    await chooseGraphic('Boundary');
    expect(footStatus()?.textContent).toBe('The active layer "Operations" is locked');
    expect(topReasons(/^The active layer "Operations" is locked/)).toHaveLength(1);
    expect(toolButton().title).toBe('The active layer "Operations" is locked');
  });

  it('a read-only panel says only that it is read only: no "fill in" for fields that cannot be filled, no mark on them', async () => {
    const browser = await setup({ user: createFakeUser({ permissions: [] }) });
    const panel = await showGraphicsPanel(browser);
    expect(footStatus()?.textContent).toBe('You may not edit objects'); // no graphic chosen: not "Choose a graphic first"
    await findAndChoose('Circular Target');
    expect(footStatus()?.textContent).toBe('You may not edit objects');
    expect(screen.queryByText(/^Fill in before placing/)).toBeNull();
    expect(inputOf(panel, 'Distance 1').disabled).toBe(true);
    expect(inputOf(panel, 'Distance 1').getAttribute('aria-invalid')).toBeNull();
    expect(within(panel.container).queryByText('Required')).toBeNull();
    // A real fault in a field that cannot be edited is not marked either (the guard, not the empty field, is what is tested).
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: 'far' } });
    expect(inputOf(panel, 'Distance 1').getAttribute('aria-invalid')).toBeNull();
    expect(within(panel.container).queryByText('Enter numbers only, one per line')).toBeNull();
  });
});

describe('an empty required field is marked only after a try (owner AUJ A, 2026-12-12)', () => {
  const marked = (panel: { readonly container: HTMLElement }, label: string) => inputOf(panel, label).getAttribute('aria-invalid') === 'true';

  it('leaving the field empty marks it; typing a value takes the mark away; the reason text was there all along', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Circular Target');
    expect(footStatus()?.textContent).toBe('Fill in before placing: AM Distances (metres): required'); // from the start
    expect(marked(panel, 'Distance 1')).toBe(false);
    fireEvent.focus(inputOf(panel, 'Distance 1'));
    fireEvent.blur(inputOf(panel, 'Distance 1'));
    expect(marked(panel, 'Distance 1')).toBe(true);
    expect(within(panel.container).getByText('Required')).toBeTruthy();
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '900' } });
    expect(marked(panel, 'Distance 1')).toBe(false);
    expect(within(panel.container).queryByText('Required')).toBeNull();
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '' } });
    expect(marked(panel, 'Distance 1')).toBe(true); // tried once: empty again, marked at once
  });

  it('leaving a field with a value does not mark it, nor does emptying it later without leaving it', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Circular Target');
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '900' } });
    fireEvent.blur(inputOf(panel, 'Distance 1'));
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '' } });
    expect(marked(panel, 'Distance 1')).toBe(false);
  });

  it('a text amplifier left with a value is not tried either; a list is tried only when all its rows are empty', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Named Area');
    const name = 'T Unique designation 1 (required)';
    fireEvent.change(inputOf(panel, name), { target: { value: 'Alpha' } });
    fireEvent.blur(inputOf(panel, name));
    fireEvent.change(inputOf(panel, name), { target: { value: '' } });
    expect(marked(panel, name)).toBe(false);

    await findAndChoose('Circular Target');
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '900' } });
    fireEvent.click(within(panel.container).getByRole('button', { name: 'Add distance' }));
    fireEvent.blur(inputOf(panel, 'Distance 2')); // an empty second row, but the list is not empty
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '' } });
    expect(marked(panel, 'Distance 1')).toBe(false);
  });

  it('a required text amplifier of blanks is empty, and marked when left; removing the last value of a list leaves it empty and marked', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Named Area');
    fireEvent.change(inputOf(panel, 'T Unique designation 1 (required)'), { target: { value: '   ' } });
    fireEvent.blur(inputOf(panel, 'T Unique designation 1 (required)'));
    expect(marked(panel, 'T Unique designation 1 (required)')).toBe(true);

    await findAndChoose('Circular Target');
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '900' } });
    fireEvent.click(within(panel.container).getByRole('button', { name: 'Add distance' }));
    expect(marked(panel, 'Distance 1')).toBe(false);
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '' } });
    fireEvent.click(within(panel.container).getByRole('button', { name: 'Remove distance 2' })); // the empty second row goes: the list is empty
    expect(marked(panel, 'Distance 1')).toBe(true);
  });

  it('pressing Place marks an empty required field only: a real fault elsewhere is not turned into a mark by it', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Circular Target');
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: 'far' } });
    await pressPlaceThatCannotStart(browser);
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '' } });
    expect(marked(panel, 'Distance 1')).toBe(false); // the fault was marked at once, but pressing did not try the empty field
  });

  it('only the field that was left empty is marked', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Rectangular Target');
    fireEvent.blur(inputOf(panel, 'Azimuth 1'));
    expect(marked(panel, 'Azimuth 1')).toBe(true);
    expect(marked(panel, 'Distance 1')).toBe(false);
  });

  it('pressing Place with a required field empty marks every empty required field and starts nothing', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Rectangular Target');
    expect(marked(panel, 'Distance 1')).toBe(false);
    expect(marked(panel, 'Azimuth 1')).toBe(false);
    await pressPlaceThatCannotStart(browser);
    expect(marked(panel, 'Distance 1')).toBe(true);
    expect(marked(panel, 'Azimuth 1')).toBe(true);
    expect(within(panel.container).getAllByText('Required')).toHaveLength(2);
    expect(footStatus()?.textContent).toBe('Fill in before placing: AM Distances (metres): required; AN Azimuths (degrees): required'); // the text is unchanged
    fireEvent.change(inputOf(panel, 'Distance 1'), { target: { value: '800' } });
    expect(marked(panel, 'Distance 1')).toBe(false);
    expect(marked(panel, 'Azimuth 1')).toBe(true);
  });

  it('a required text amplifier is marked the same way', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Named Area');
    expect(marked(panel, 'T Unique designation 1 (required)')).toBe(false);
    fireEvent.blur(inputOf(panel, 'T Unique designation 1 (required)'));
    expect(marked(panel, 'T Unique designation 1 (required)')).toBe(true);
  });

  it('another graphic starts unmarked again, and so does the next one after a placing', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Circular Target');
    await pressPlaceThatCannotStart(browser);
    expect(marked(panel, 'Distance 1')).toBe(true);
    await findAndChoose('Rectangular Target');
    await findAndChoose('Circular Target');
    expect(marked(panel, 'Distance 1')).toBe(false); // the old try is forgotten

    await findAndChoose('Named Area');
    await pressPlaceThatCannotStart(browser);
    expect(marked(panel, 'T Unique designation 1 (required)')).toBe(true);
    fireEvent.change(inputOf(panel, 'T Unique designation 1 (required)'), { target: { value: 'Alpha' } });
    await clickTool();
    act(() => {
      browser.map.completeInteraction([18.0686, 59.3293]);
    });
    await settle();
    expect(inputOf(panel, 'T Unique designation 1 (required)').value).toBe(''); // the text amplifier is cleared for the next graphic
    expect(marked(panel, 'T Unique designation 1 (required)')).toBe(false); // and the next one starts unmarked
  });

  it('a read-only panel keeps Place disabled, and its fields are not marked', async () => {
    const readOnly = await setup({ user: createFakeUser({ permissions: [] }) });
    const panel = await showGraphicsPanel(readOnly);
    await findAndChoose('Circular Target');
    expect(toolButton().disabled).toBe(true);
    expect(marked(panel, 'Distance 1')).toBe(false);
  });

  it('with no graphic chosen, Place stays disabled', async () => {
    const browser = await setup();
    await showGraphicsPanel(browser);
    expect(toolButton().disabled).toBe(true);
  });
});

describe('the amplifier lists (UXA, 2026-12-12)', () => {
  it('names a row by its value, with a screen-reader-only label, and the buttons by the value, not by the long title', async () => {
    const browser = await setup();
    const panel = await showGraphicsPanel(browser);
    await findAndChoose('Rectangular Target');
    const view = within(panel.container);
    // The legend says what the list is, once; the row and the buttons need not repeat it.
    expect(view.getByText('AM Distances (metres) (required)').tagName).toBe('LEGEND');
    expect(view.queryByText(/Add value to/)).toBeNull();
    const row = view.getByLabelText('Distance 1');
    expect(row.closest('.draw-tactical-list-row')?.querySelector('label')?.className).toContain('emc2-visually-hidden');
    expect(view.getByRole('button', { name: 'Add distance' })).toBeTruthy();
    expect(view.getByRole('button', { name: 'Add azimuth' })).toBeTruthy();
    fireEvent.click(view.getByRole('button', { name: 'Add distance' }));
    expect(view.getByLabelText('Distance 2')).toBeTruthy();
    expect(view.getByRole('button', { name: 'Remove distance 2' })).toBeTruthy();
    // The remove button is in the row with the input, so it sits beside the input (CSS: the row aligns to the top).
    expect(view.getByRole('button', { name: 'Remove distance 2' }).closest('.draw-tactical-list-row')).toBe(view.getByLabelText('Distance 2').closest('.draw-tactical-list-row'));
  });
});

describe('placeReason, in the tooltip order', () => {
  const state = (over: Partial<GraphicsState>): GraphicsState => ({ tool: false, readOnly: false, lockedTitle: null, toolReason: null, hint: null, ...over }) as GraphicsState;
  it('is the locked layer, else what is missing, else the hint; only the hint when read only; nothing while the tool runs', () => {
    expect(placeReason(state({ readOnly: true, toolReason: 'Missing', hint: 'Hint' }))).toBe('Hint');
    expect(placeReason(state({ lockedTitle: 'Locked', toolReason: 'Missing', hint: 'Hint' }))).toBe('Locked');
    expect(placeReason(state({ toolReason: 'Missing', hint: 'Hint' }))).toBe('Missing');
    expect(placeReason(state({ hint: 'Hint' }))).toBe('Hint');
    expect(placeReason(state({}))).toBeNull();
    expect(placeReason(state({ tool: true, lockedTitle: 'Locked', toolReason: 'Missing', hint: 'Hint' }))).toBeNull();
  });
});
