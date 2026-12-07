import { cleanup, fireEvent, render, screen, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { settingsServices } from '../../testing/fakes.ts';
import { PluginSettingsView } from './PluginSettingsView.tsx';
import { fieldOf, isEnabled, isVisible, type Field } from './schema.ts';

/** Like gmti's links (CR-0060's example): a port for a TCP client or a sending UDP link, a listening port for the rest. */
const LINK = {
  type: 'object',
  properties: {
    name: { type: 'string', title: 'Name' },
    enabled: { type: 'boolean', title: 'Enabled', default: true },
    mode: { enum: ['tcp-client', 'tcp-server', 'udp'], title: 'Mode', default: 'tcp-client' },
    direction: { enum: ['in', 'out'], title: 'Direction', default: 'in' },
    port: {
      type: 'integer', title: 'Port',
      'x-emc2': { visibleWhen: { anyOf: [{ property: 'mode', in: ['tcp-client'] }, { allOf: [{ property: 'mode', in: ['udp'] }, { property: 'direction', in: ['out'] }] }] } },
    },
    listen: {
      type: 'object', title: 'Listen',
      'x-emc2': { visibleWhen: { anyOf: [{ property: 'mode', in: ['tcp-server'] }, { allOf: [{ property: 'mode', in: ['udp'] }, { property: 'direction', in: ['in'] }] }] } },
      properties: { port: { type: 'integer', title: 'Port' } },
    },
    note: { type: 'string', title: 'Note', 'x-emc2': { enabledWhen: { allOf: [{ property: 'mode', in: ['udp', 'tcp-server'] }, { property: 'direction', in: ['out'] }] } } },
  },
};

const propertiesOf = (field: Field) => (field.kind === 'object' ? field.properties : []);
const property = (schema: unknown, name: string) => {
  const found = propertiesOf(fieldOf(schema, 'Settings')).find((p) => p.name === name);
  if (found === undefined) throw new Error(`no ${name}`);
  return found;
};

describe('allOf and anyOf in enabledWhen and visibleWhen (SDK 1.11.0, CR-0060 part 1)', () => {
  it('holds as the SDK says, defaults counted, and says the condition in words', () => {
    const port = property(LINK, 'port');
    expect(port.visibleWhen).toMatchObject({ properties: ['mode', 'direction'], words: 'Mode is tcp-client or (Mode is udp and Direction is out)' });
    expect(isVisible(port, {})).toBe(true); // the default, tcp-client
    expect(isVisible(port, { mode: 'udp' })).toBe(false); // the default direction, in
    expect(isVisible(port, { mode: 'udp', direction: 'out' })).toBe(true);
    expect(isVisible(port, { mode: 'tcp-server' })).toBe(false);

    const note = property(LINK, 'note');
    expect(note.enabledWhen?.words, 'a leaf of several values in an allOf is bracketed').toBe('(Mode is udp or tcp-server) and Direction is out');
    expect(isEnabled(note, { mode: 'tcp-server', direction: 'out' })).toBe(true);
    expect(isEnabled(note, { mode: 'udp' })).toBe(false);
  });

  it('cannot use a broken compound as a whole: reported with the place inside it, and the field shown and enabled', () => {
    const told: [string, string][] = [];
    const schema = {
      type: 'object',
      properties: {
        mode: { enum: ['a', 'b'] },
        typo: { type: 'string', 'x-emc2': { visibleWhen: { anyOf: [{ property: 'mode', in: ['a'] }, { property: 'mod', in: ['b'] }] } } },
        one: { type: 'string', 'x-emc2': { enabledWhen: { allOf: [{ property: 'mode', in: ['a'] }] } } },
        both: { type: 'string', 'x-emc2': { enabledWhen: { allOf: [{ property: 'mode', in: ['a'] }, { property: 'mode', in: ['b'] }], anyOf: [] } } },
      },
    };
    const field = fieldOf(schema, 'Settings', (path, problem) => { told.push([path, problem]); });
    expect(told).toEqual([
      ['/properties/typo/x-emc2/visibleWhen', 'anyOf/1: there is no field "mod" beside it'],
      ['/properties/one/x-emc2/enabledWhen', 'its allOf needs 2 to 8 conditions and nothing beside it, nested at most 3 levels'],
      ['/properties/both/x-emc2/enabledWhen', 'its allOf needs 2 to 8 conditions and nothing beside it, nested at most 3 levels'],
    ]);
    const typo = propertiesOf(field).find((p) => p.name === 'typo');
    expect(typo?.visibleWhen).toBeUndefined();
    expect(typo !== undefined && isVisible(typo, { mode: 'b' })).toBe(true);
  });
});

/** A server with the links; `values` as stored. */
function server(values: unknown, columns: unknown) {
  const schema = { type: 'object', properties: { links: { type: 'array', title: 'Links', 'x-emc2': { item: { name: 'name', noun: 'link', state: 'enabled', columns } }, items: LINK } } };
  return settingsServices(vi.fn<typeof fetch>(() => Promise.resolve(Response.json({ schema, values }))));
}

const cells = (name: string) => within(screen.getByRole('button', { name }).closest('tr') as HTMLElement).getAllByRole('cell').map((c) => c.textContent);

describe('the item table with the form\'s conditions (SDK 1.11.0, CR-0060 part 2; owner ALS A)', () => {
  afterEach(cleanup);

  const LINKS = [
    { name: 'client', enabled: true, mode: 'tcp-client', port: 4607, listen: { port: 9 } },
    { name: 'listener', enabled: false, mode: 'udp', direction: 'in', port: 1, listen: { port: 5000 } },
    { name: 'sender', mode: 'udp', direction: 'out', port: 6000 },
  ];

  it('shows a {label, show} column\'s first shown path, "–" where the row\'s form hides the field, and the label as its header', async () => {
    const columns = ['mode', { label: 'Port', show: ['/port', '/listen/port'] }, 'port', { label: 'Listening', show: ['/listen/port'] }];
    render(<PluginSettingsView pluginId="gmti" services={server({ links: LINKS }, columns)} />);
    await screen.findByRole('button', { name: 'client' });
    const headers = screen.getAllByRole('columnheader').map((h) => h.textContent);
    expect(headers).toEqual(['Name', 'Mode', 'Port', 'Port', 'Listening', 'Enabled']);
    expect(cells('client'), 'its listen object hidden: "–", though stored').toEqual(['tcp-client', '4607', '4607', '–', 'On']);
    expect(cells('listener'), 'the port hidden: the listening port; the plain column "–"').toEqual(['udp', '5000', '–', '5000', 'Off']);
    expect(cells('sender')).toEqual(['udp', '6000', '6000', '–', 'On']);
  });

  it('says a compound condition in words in the form\'s note', async () => {
    render(<PluginSettingsView pluginId="gmti" services={server({ links: LINKS }, ['mode'])} />);
    fireEvent.click(await screen.findByRole('button', { name: 'client' }));
    const form = within(screen.getByRole('complementary', { name: 'client' }));
    expect(form.getByText('Used only when (Mode is udp or tcp-server) and Direction is out.')).toBeTruthy();
  });

  it('reads the state\'s default for a link stored without it, in the table and the form\'s head (ALS A)', async () => {
    render(<PluginSettingsView pluginId="gmti" services={server({ links: LINKS }, ['mode'])} />);
    fireEvent.click(await screen.findByRole('button', { name: 'sender' }));
    expect(cells('sender')).toEqual(['udp', 'On']);
    const form = within(screen.getByRole('complementary', { name: 'sender' }));
    expect(form.getByText('On')).toBeTruthy();
    expect(form.getByRole<HTMLInputElement>('checkbox', { name: 'Enabled' }).checked, 'as the form shows it').toBe(true);
  });
});
