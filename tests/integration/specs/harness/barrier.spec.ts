// Quick run: @harness
// Quick run of this file alone: node tests/integration/run.mjs --skip-build -- specs/harness/barrier.spec.ts
import { expect, test } from '@playwright/test';
import { isMarker, pageQuiet, serverQuiet } from '../../lib/barrier';
import { watchRequests, type Request } from '../../lib/fields';
import { createSymbol, LiveClient, seededLayer } from '../../lib/live.mjs';
import { withM0 } from '../../lib/m0';

// lib/barrier.ts catches what it must (TEST-5 of the external review of M11): a change already on its way when the
// barrier begins has arrived when it ends.
// - serverQuiet: a change applied through another connection, not waited for, is in the subscription's events
//   after `serverQuiet(live, 0)`, without a wait of its own.
// - pageQuiet: a request the page sent, not waited for, has been sent before the marker and answered when
//   `pageQuiet(page, 0)` returns.

test('serverQuiet: a change applied through another connection is in the subscription\'s events after the barrier, with no minimum wait', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ server, live, snapshot }) => {
    const watcher = await LiveClient.open(server.baseUrl);
    try {
      await watcher.subscribe({ workspaces: ['*'] });
      const symbol = createSymbol(seededLayer(snapshot), 0, { name: 'ITA barrier, late' });
      live.send({ type: 'change-request', request: symbol }); // not waited for
      await expect.poll(async () => (await live.getObjects([symbol.entityId])).found.length, { message: 'applied' }).toBe(1);
      const seen = watcher.events.some((e: { entityId: string }) => e.entityId === symbol.entityId);
      testInfo.annotations.push({ type: 'before the barrier', description: `the watcher had the event: ${seen}` });
      await serverQuiet(watcher, 0);
      expect(watcher.events.map((e: { entityId: string }) => e.entityId), 'the change is in the events after the barrier').toContain(symbol.entityId);
    } finally {
      await watcher.close();
    }
  });
});

test('pageQuiet: a request the page sent and did not wait for is sent before the marker and answered when the barrier returns', async ({ browser }, testInfo) => {
  await withM0(testInfo, browser, async ({ open }) => {
    let sent: Request[] = [];
    const page = await open((p) => {
      sent = watchRequests(p);
    });
    const late = '01900000-0000-7000-8000-00000000a7e1';
    await page.evaluate((entityId) => {
      const w = window as unknown as { __itaProbe: { changes: { submit(r: unknown): Promise<any> } }; __itaLate?: unknown };
      void w.__itaProbe.changes.submit({ entityType: 'object', operation: 'delete', entityId }).then((o) => (w.__itaLate = o));
    }, late);
    await pageQuiet(page, 0);
    expect(await page.evaluate(() => (window as unknown as { __itaLate?: { outcome: string } }).__itaLate?.outcome), 'the earlier request answered').toBe('rejected');
    await expect.poll(() => sent.findIndex(isMarker), { message: 'the marker sent' }).toBeGreaterThanOrEqual(0);
    expect(sent.findIndex((r) => r.entityId === late), 'sent before the marker').toBeLessThan(sent.findIndex(isMarker));
  }, { probe: true });
});
