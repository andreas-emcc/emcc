import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import {
  MAX_CONDITION_DEPTH, MAX_CONDITION_ENTRIES, itemCell, itemColumns, itemTableColumns, settingsConditionHolds,
  settingsHintsProblem, type SettingsCondition, type SettingsSchema,
} from '../src/index.ts';

/**
 * SDK 1.11.0, CR-0060 (owner ALQ A, 2026-12-01; CQ1 to CQ3 A): a condition on several fields
 * (`allOf`, `anyOf`), and table columns that show what the form shows (a cell "–" where the form hides
 * its field; a column `{ label, show }`). Built for gmti's udp in link, which showed the peer's Port.
 */
const leaf = (property: string, ...values: (string | number | boolean)[]): SettingsCondition => ({ property, in: values });
/** gmti's peer: tcp-client, or udp and out. */
const peer: SettingsCondition = { anyOf: [leaf('mode', 'tcp-client'), { allOf: [leaf('mode', 'udp'), leaf('direction', 'out')] }] };
/** gmti's listen: tcp-server, or udp and in. */
const listening: SettingsCondition = { anyOf: [leaf('mode', 'tcp-server'), { allOf: [leaf('mode', 'udp'), leaf('direction', 'in')] }] };

const linkProperties = (host: SettingsCondition, listen: SettingsCondition): Record<string, SettingsSchema> => ({
  id: { type: 'string', readOnly: true },
  name: { type: 'string', title: 'Name' },
  enabled: { type: 'boolean', title: 'Enabled', default: true },
  mode: { title: 'Mode', enum: ['tcp-client', 'tcp-server', 'udp'], default: 'tcp-client' },
  direction: { title: 'Direction', enum: ['in', 'out', 'both'], default: 'in' },
  host: { type: 'string', title: 'Host', 'x-emc2': { visibleWhen: host } },
  port: { type: 'integer', title: 'Port', 'x-emc2': { visibleWhen: host } },
  listen: {
    type: 'object', title: 'Listen on', 'x-emc2': { visibleWhen: listen },
    properties: { address: { type: 'string', title: 'Address', default: '127.0.0.1' }, port: { type: 'integer', title: 'Port' } },
  },
});

const links = (columns: unknown[], host = peer, listen = listening): SettingsSchema => ({
  type: 'object',
  properties: {
    links: {
      type: 'array', title: 'Links',
      'x-emc2': { item: { name: 'name', noun: 'link', state: 'enabled', id: 'id', columns: columns as never } },
      items: { type: 'object', properties: linkProperties(host, listen) },
    },
  },
});
const list = (schema: SettingsSchema) => schema.properties!.links!;
const properties = linkProperties(peer, listening);

describe('a condition on several fields (CR-0060 part 1)', () => {
  it('evaluates allOf and anyOf, a leaf as before', () => {
    const holds = (o: Record<string, unknown>) => settingsConditionHolds(peer, o, properties, 'host');
    expect(holds({ mode: 'tcp-client', direction: 'in' })).toBe(true);
    expect(holds({ mode: 'udp', direction: 'out' })).toBe(true);
    expect(holds({ mode: 'udp', direction: 'in' })).toBe(false);
    expect(holds({ mode: 'tcp-server' })).toBe(false);
    expect(settingsConditionHolds(leaf('mode', 'udp'), { mode: 'udp' }, properties)).toBe(true);
    expect(settingsConditionHolds(leaf('mode', 'udp'), { mode: 'tcp-server' }, properties)).toBe(false);
  });

  it('takes an absent sibling at its default, and holds with neither', () => {
    // mode defaults to tcp-client, direction to in
    expect(settingsConditionHolds(peer, {}, properties)).toBe(true);
    expect(settingsConditionHolds(listening, {}, properties)).toBe(false);
    expect(settingsConditionHolds(leaf('host', 'x'), {}, properties)).toBe(true); // host has no default
    expect(settingsConditionHolds({ allOf: [leaf('mode', 'udp'), leaf('direction', 'in')] }, { mode: 'udp' }, properties)).toBe(true);
  });

  it('gives null for a condition the form cannot use, as a whole', () => {
    const cannot = (c: unknown, self?: string) => settingsConditionHolds(c, { mode: 'udp', direction: 'out' }, properties, self);
    expect(cannot({ anyOf: [leaf('mode', 'udp'), leaf('nope', 'x')] })).toBeNull(); // one leaf cannot be used
    expect(cannot({ anyOf: [leaf('mode', 'udp'), { property: 'direction', in: [] }] })).toBeNull();
    expect(cannot({ anyOf: [leaf('mode', 'udp')] })).toBeNull(); // fewer than 2
    expect(cannot({ allOf: [leaf('mode', 'udp'), leaf('direction', 'out')], anyOf: [] })).toBeNull();
    expect(cannot(peer, 'mode')).toBeNull(); // names the field itself
    expect(cannot('udp')).toBeNull();
    expect(cannot({ anyOf: [leaf('mode', 'udp'), { anyOf: [leaf('mode', 'udp'), { allOf: [leaf('mode', 'udp'), leaf('direction', 'out')] }] }] })).toBeNull();
  });

  it('is checked by the hints check: shape, entries, depth and every leaf, with its place', () => {
    const hints = (when: unknown) => settingsHintsProblem({
      type: 'object', properties: { mode: { enum: ['a', 'b'] }, direction: { enum: ['in', 'out'] }, port: { type: 'integer', 'x-emc2': { visibleWhen: when as never } } },
    });
    expect(hints(leaf('mode', 'a'))).toBeNull();
    expect(hints({ anyOf: [leaf('mode', 'a'), { allOf: [leaf('mode', 'b'), leaf('direction', 'out')] }] })).toBeNull();
    expect(hints({ anyOf: [leaf('mode', 'a'), { allOf: [leaf('mode', 'b'), leaf('nope', 'out')] }] }))
      .toBe('/properties/port/x-emc2: visibleWhen anyOf/1/allOf/1 names nope, not a sibling');
    expect(hints({ allOf: [leaf('mode', 'a'), leaf('port', 1)] })).toBe('/properties/port/x-emc2: visibleWhen allOf/1 names the field itself');
    expect(hints({ allOf: [leaf('mode', 'a')] })).toContain(`needs 2 to ${MAX_CONDITION_ENTRIES} conditions in allOf`);
    expect(hints({ anyOf: Array.from({ length: MAX_CONDITION_ENTRIES + 1 }, () => leaf('mode', 'a')) })).toContain('needs 2 to 8 conditions in anyOf');
    expect(hints({ anyOf: [leaf('mode', 'a'), leaf('mode', 'b')], property: 'mode' })).toContain('has a key beside anyOf');
    const deep = { anyOf: [leaf('mode', 'a'), { allOf: [leaf('mode', 'b'), { anyOf: [leaf('direction', 'in'), leaf('direction', 'out')] }] }] };
    expect(hints(deep)).toBe(`/properties/port/x-emc2: visibleWhen anyOf/1/allOf/1 nests deeper than ${MAX_CONDITION_DEPTH} levels`);
    expect(hints({ oneOf: [leaf('mode', 'a'), leaf('mode', 'b')] })).toContain('has a key other than property and in');
  });

  it('keeps a drawn field from carrying enabledWhen in either form', () => {
    const drawn = (enabledWhen: unknown) => settingsHintsProblem({
      type: 'object', properties: { mode: { enum: ['a', 'b'] }, n: { enum: [1] }, wms: { type: 'string', 'x-emc2': { field: 'wms-source', enabledWhen: enabledWhen as never } } },
    });
    expect(drawn({ anyOf: [leaf('mode', 'a'), leaf('n', 1)] })).toBe('/properties/wms/x-emc2: field is drawn by the plugin, so it cannot carry enabledWhen');
  });
});

describe('table columns that show what the form shows (CR-0060 part 2)', () => {
  const gmti = links(['direction', 'mode', 'host', { label: 'Port', show: ['/port', '/listen/port'] }]);
  const udpIn = { id: 'a', name: 'vista-in', mode: 'udp', direction: 'in', listen: { port: 64395 }, port: 59786, host: '127.0.0.1' };
  const udpOut = { id: 'b', name: 'vista', mode: 'udp', direction: 'out', host: '127.0.0.1', port: 59786 };
  const server = { id: 'c', name: 'north', mode: 'tcp-server', listen: { address: '0.0.0.0', port: 4607 } };
  const client = { id: 'd', name: 'south', host: 'radar', port: 4607 }; // mode at its default, tcp-client

  it('lists the columns with their headers, keys and paths', () => {
    expect(itemTableColumns(list(gmti))).toEqual([
      { key: 'direction', label: 'Direction', paths: ['/direction'] },
      { key: 'mode', label: 'Mode', paths: ['/mode'] },
      { key: 'host', label: 'Host', paths: ['/host'] },
      { key: '/port /listen/port', label: 'Port', paths: ['/port', '/listen/port'] },
    ]);
  });

  it("shows gmti's port where it is used, and the ITA's udp in link its listening port", () => {
    const row = (item: unknown) => itemTableColumns(list(gmti)).map((c) => itemCell(list(gmti), c, item));
    expect(row(udpIn)).toEqual(['in', 'udp', undefined, 64395]); // the stored peer port 59786 is not shown
    expect(row(udpOut)).toEqual(['out', 'udp', '127.0.0.1', 59786]);
    expect(row(server)).toEqual([undefined, 'tcp-server', undefined, 4607]);
    expect(row(client)).toEqual([undefined, undefined, 'radar', 4607]); // absent values stay absent; defaults are not filled in
    expect(row(null)).toEqual([undefined, undefined, undefined, undefined]);
  });

  it("leaves a string column's cell empty where the form hides its field", () => {
    const plain = links(['mode', 'host', 'port']);
    const row = (item: unknown) => itemTableColumns(list(plain)).map((c) => itemCell(list(plain), c, item));
    expect(row(udpIn)).toEqual(['udp', undefined, undefined]);
    expect(row(udpOut)).toEqual(['udp', '127.0.0.1', 59786]);
  });

  it('shows a field whose condition the form cannot use, as the form does', () => {
    const odd = links(['port'], { anyOf: [leaf('mode', 'udp'), leaf('nope', 'x')] });
    expect(itemCell(list(odd), itemTableColumns(list(odd))[0]!, udpIn)).toBe(59786);
  });

  it("shows the template's both link its two ports, in two columns", () => {
    const sends: SettingsCondition = { anyOf: [leaf('mode', 'tcp-client'), { allOf: [leaf('mode', 'udp'), leaf('direction', 'out', 'both')] }] };
    const receives: SettingsCondition = { anyOf: [leaf('mode', 'tcp-server'), { allOf: [leaf('mode', 'udp'), leaf('direction', 'in', 'both')] }] };
    const template = links(['mode', 'direction', 'host', 'port', { label: 'Listen port', show: ['/listen/port'] }], sends, receives);
    const row = (item: unknown) => itemTableColumns(list(template)).map((c) => itemCell(list(template), c, item));
    expect(row({ mode: 'udp', direction: 'both', host: 'peer', port: 5000, listen: { port: 5001 } })).toEqual(['udp', 'both', 'peer', 5000, 5001]);
    expect(row({ mode: 'udp', direction: 'in', host: 'peer', port: 5000, listen: { port: 5001 } })).toEqual(['udp', 'in', undefined, undefined, 5001]);
    expect(row({ mode: 'udp', direction: 'out', port: 5000, listen: { port: 5001 } })).toEqual(['udp', 'out', undefined, 5000, undefined]);
  });

  it('keeps the deprecated itemColumns to the string columns, and the defaults as before', () => {
    expect(itemColumns(list(gmti))).toEqual(['direction', 'mode', 'host']);
    const bare: SettingsSchema = { ...list(gmti), 'x-emc2': { item: { name: 'name', noun: 'link', id: 'id' } } };
    expect(itemColumns(bare)).toEqual(['enabled', 'mode', 'direction']);
    expect(itemTableColumns(bare).map((c) => c.key)).toEqual(['enabled', 'mode', 'direction']);
  });

  it('gives no label for a string column whose property has no title, so the shell names it', () => {
    const untitled: SettingsSchema = { type: 'array', 'x-emc2': { item: { name: 'name', noun: 'link', columns: ['kind'] } }, items: { type: 'object', properties: { name: { type: 'string' }, kind: { type: 'string' } } } };
    expect(itemTableColumns(untitled)).toEqual([{ key: 'kind', paths: ['/kind'] }]);
  });

  it('is checked by the hints check: label, paths, nesting, and no field in two columns', () => {
    const hints = (columns: unknown[]) => settingsHintsProblem(links(columns));
    expect(hints(['direction', 'mode', 'host', { label: 'Port', show: ['/port', '/listen/port'] }])).toBeNull();
    expect(hints([{ label: 'Port', show: ['/listen/port'] }, 'port'])).toBeNull();
    expect(hints(['port', { label: 'Port', show: ['/port', '/listen/port'] }])).toContain('columns/1 shows /port, which another column shows');
    expect(hints([{ label: 'Port', show: ['/port'] }, 'port'])).toContain('columns names port, which another column shows');
    expect(hints(['host', 'host'])).toContain('columns names a property twice'); // 1.8.0's message
    expect(hints([{ label: '', show: ['/port'] }])).toContain('columns/0 label is not 1 to 32 characters');
    expect(hints([{ label: 'Port', show: [] }])).toContain('columns/0 show is not a list of 1 to 4 paths');
    expect(hints([{ label: 'Port', show: ['/port'], width: 2 }])).toContain('has a key other than label and show');
    expect(hints([{ label: 'Port', show: ['port'] }])).toContain('not a JSON Pointer');
    expect(hints([{ label: 'Port', show: ['/listen/port/x'] }])).toContain('not a JSON Pointer');
    expect(hints([{ label: 'Port', show: ['/nope'] }])).toContain('nope is not a property of the items');
    expect(hints([{ label: 'Port', show: ['/host/x'] }])).toContain('not a property inside an object property');
    expect(hints([{ label: 'Port', show: ['/listen/nope'] }])).toContain('not a property inside an object property');
    expect(hints([{ label: 'Who', show: ['/name'] }])).toContain("the item's name, state or id");
    expect(hints([{ label: 'Id', show: ['/id'] }])).toContain("the item's name, state or id");
    expect(hints(['id'])).toContain('id is also a column');
    expect(hints([7])).toContain('columns names 7, not a property of the items'); // 1.8.0's message
  });
});

describe('the model example manifest-settings-conditions.json (CR-0060)', () => {
  it('passes the hints check, and shows a udp in link its listening port', () => {
    const example = JSON.parse(readFileSync(new URL('../../../model/examples/valid/manifest-settings-conditions.json', import.meta.url), 'utf8')) as { settings: SettingsSchema };
    expect(settingsHintsProblem(example.settings)).toBeNull();
    const links = example.settings.properties!.links!;
    const row = (item: unknown) => itemTableColumns(links).map((c) => itemCell(links, c, item));
    expect(row({ name: 'vista-in', mode: 'udp', direction: 'in', listen: { port: 64395 }, port: 59786 })).toEqual(['in', 'udp', undefined, 64395]);
  });
});
