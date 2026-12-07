// Quick run: @plugin-cot @tak
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { expect, test } from '@playwright/test';
import { setLinks, type CotObject } from '../../lib/cot';
import { LiveClient } from '../../lib/live.mjs';
import { withOwnServers } from '../../lib/own-server';
import { installPlugins } from '../../lib/plugins.mjs';
import { root } from '../../lib/server.mjs';
import { startTakDouble } from '../../lib/tak-double.mjs';

// cot's criterion 38 (docs/plugins/briefs/cot.md, T-129) with WinTAK's own events (M10 T2, L5): the owner's five units
// S1 to S5, sent from WinTAK through the ESA's TAK Server and recorded (fixtures/wintak/, its README). The TAK double
// sends each to a cot `in` link, with its times set to now (the recordings go stale on 2026-12-01) and nothing else
// changed. Each becomes an APP-6D symbol as the criterion says, at its position (latitude ≠ longitude), named by its
// callsign.

test.describe.configure({ timeout: 120_000 });

const FIXTURES = join(root, 'tests', 'integration', 'fixtures', 'wintak');

type Event = { state: CotObject | null };

/** A recorded event with time, start and stale moved to now, keeping its stale span; everything else as recorded. */
function fresh(name: string): { xml: string; uid: string } {
  const xml = readFileSync(join(FIXTURES, `${name}.xml`), 'utf8');
  const at = (attr: string) => Date.parse(xml.match(new RegExp(`\\s${attr}="([^"]+)"`))![1]);
  const shift = Date.now() - at('start');
  const moved = xml.replace(/\s(time|start|stale)="([^"]+)"/g, (_, attr: string, value: string) => ` ${attr}="${new Date(Date.parse(value) + shift).toISOString()}"`);
  return { xml: moved, uid: xml.match(/\suid="([^"]+)"/)![1] };
}

/** The APP-6D body without the version: context, identity, set, status, HQ/TF/dummy, amplifier (echelon), entity. */
function body(sidc: string): string {
  return sidc.slice(2, 16);
}

test('criterion 38 with WinTAK\'s recorded events: S1 infantry (10, 121100); S2 echelon 17; S3 echelon 17 without HQ; S4 echelon 16 with its amp modifiers and the remarks as the description; S5 symbol set 30, 120200', async ({}, testInfo) => {
  const double = await startTakDouble();
  try {
    await withOwnServers(testInfo, async (folders, start) => {
      installPlugins(folders.pluginsDir, { only: ['cot'] });
      const server = await start();
      const live = await LiveClient.open(server.baseUrl);
      try {
        await live.subscribe();
        await setLinks(server, [{ name: 'wintak', port: double.port }]);
        await double.waitForConnections(1);

        const objects: Record<string, CotObject> = {};
        for (const name of ['S1', 'S2', 'S3', 'S4', 'S5']) {
          const { xml, uid } = fresh(name);
          double.sendRaw(xml);
          const of = () => (live.events as Event[]).filter((e) => e.state?.meta?.externalRef?.system === 'cot' && e.state.meta.externalRef.id === uid).at(-1)?.state;
          await expect.poll(() => of() !== undefined, { timeout: 20_000, message: `${name}'s object` }).toBe(true);
          objects[name] = of()!;
        }
        testInfo.annotations.push({ type: 'symbols', description: JSON.stringify(Object.fromEntries(Object.entries(objects).map(([n, o]) => [n, o.symbol]))) });

        for (const [name, object] of Object.entries(objects)) {
          expect(object.symbol?.standard, `${name}: APP-6D`).toBe('APP-6D');
          expect(object.properties?.name, `${name}: named by its callsign`).toBe(name);
          expect(object).toMatchObject({ dataType: 'cot.cot', dataSource: 'wintak' });
        }
        //                                     context, identity, set, status, HQ/TF/D, echelon, entity
        expect(body(objects.S1.symbol!.sidc), 'S1: infantry').toBe('0' + '3' + '10' + '0' + '0' + '00' + '121100');
        expect(body(objects.S2.symbol!.sidc), 'S2: the code\'s G, echelon 17').toBe('0' + '3' + '10' + '0' + '0' + '17' + '121100');
        expect(body(objects.S3.symbol!.sidc), 'S3: the A at position 10 is the function\'s, so no HQ').toBe('0' + '3' + '10' + '0' + '0' + '17' + '121100');
        expect(body(objects.S4.symbol!.sidc), 'S4: echelon 16').toBe('0' + '3' + '10' + '0' + '0' + '16' + '121100');
        expect(body(objects.S5.symbol!.sidc), 'S5: sea surface, combatant').toBe('0' + '3' + '30' + '0' + '0' + '00' + '120200');
        expect(objects.S4.symbol!.modifiers, 'S4: WinTAK\'s amp').toMatchObject({ uniqueDesignation: 'Alpha Co', higherFormation: '1st Mech Div', quantity: '120', combatEffectiveness: 'Excellent' });
        expect(objects.S4.properties?.description, 'S4: the remarks').toBe('Qty: 120, Higher: 1st Mech Div, Status: Green');

        // Where WinTAK put them (lon, lat).
        const at = { S1: [17.306, 62.391], S2: [17.316, 62.393], S3: [17.326, 62.395], S4: [17.336, 62.397], S5: [17.45, 62.37] };
        for (const [name, [lon, lat]] of Object.entries(at)) {
          const [x, y] = objects[name].geometry.coordinates;
          expect(Math.hypot(x - lon, y - lat), `${name} at ${lat} N ${lon} E`).toBeLessThan(1e-6);
        }
      } finally {
        await live.close();
      }
    });
  } finally {
    await double.close();
  }
});
