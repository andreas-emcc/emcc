import { describe, expect, it } from 'vitest';
import { applyPreset, formSections, matchingPreset, settingsHintsProblem, settingsTextProblem, type SettingsSchema } from '@emc2/plugin-sdk';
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

// M10 F10 (brief section 11 function 38, criterion 55): the output link's Quality group and its presets.
describe('the Quality presets (criterion 55)', () => {
  const link = manifest.settings.properties.links.items as unknown as SettingsSchema;
  const list = manifest.settings.properties.links as unknown as SettingsSchema;
  const quality = formSections(link, list).find((s) => s.id === 'quality');
  const FIELDS = ['bitrate', 'keyframeSeconds', 'sampling', 'haze', 'degraded'];
  /** A new link's values: what the form shows before an admin changes one. */
  const defaults = Object.fromEntries(FIELDS.map((f) => [f, link.properties?.[f]?.default]));

  it('holds the five fields, before Video and Picture, and they are no longer in those groups', () => {
    const titles = formSections(link, list).map((s) => s.label);
    expect(titles.indexOf('Quality')).toBeLessThan(titles.indexOf('Video'));
    expect(titles.indexOf('Video')).toBeLessThan(titles.indexOf('Picture'));
    const groups = (link['x-emc2']?.groups ?? []) as readonly { id: string; properties: readonly string[] }[];
    expect(groups.find((g) => g.id === 'quality')?.properties).toEqual(FIELDS);
    for (const g of groups.filter((g) => g.id !== 'quality')) expect(g.properties.filter((p) => FIELDS.includes(p))).toEqual([]);
  });

  it("offers the brief's three presets, each with values valid against the fields' schemas (the hints check)", () => {
    expect(quality?.presets?.map((p) => [p.id, p.label])).toEqual([
      ['low-bandwidth', 'Low-bandwidth downlink'],
      ['standard', 'Standard'],
      ['hd', 'HD'],
    ]);
    expect(settingsHintsProblem(manifest.settings)).toBeNull(); // the presets' values against their properties
    for (const p of quality?.presets ?? []) expect(Object.keys(p.values).sort()).toEqual([...FIELDS].sort());
  });

  it("shows HD for HD's values, Custom for a new link's defaults (the owner's choice), and each preset for its own values", () => {
    const presets = quality ?? {};
    expect(matchingPreset(presets, { bitrate: 8, keyframeSeconds: 1, sampling: 'bilinear', haze: true, degraded: { enabled: false, haze: 50, noise: 30 } }, link)).toBe('hd');
    expect(matchingPreset(presets, defaults, link)).toBeNull();
    expect(matchingPreset(presets, {}, link)).toBeNull(); // a saved link that relies on the defaults: Custom too
    for (const p of quality?.presets ?? []) expect(matchingPreset(presets, applyPreset(presets, p.id, defaults), link)).toBe(p.id);
  });

  it('goes back to Custom once one of the fields is changed', () => {
    const presets = quality ?? {};
    const standard = applyPreset(presets, 'standard', defaults);
    expect(matchingPreset(presets, { ...standard, bitrate: 3 }, link)).toBeNull();
    expect(matchingPreset(presets, { ...standard, degraded: { enabled: true, haze: 50, noise: 31 } }, link)).toBeNull();
  });
});
