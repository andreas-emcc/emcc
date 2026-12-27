// Barriers for the checks that something did NOT happen (TEST-5 of the external review of M11, MCA 2026-12-13; owner,
// in the ITA's session: "Wait, then barrier").
//
// A fixed wait (`page.waitForTimeout`) alone proves absence only on the test's clock: a change already on its way but
// slowed by load can come after it, and the check passes (retries are 0). The review proposed waiting for a later
// `changes` message, sent "every 200 ms", instead. The server sends `changes` only when something changed (its
// SessionWorker skips an empty batch), so there is no idle beat to wait for, and a barrier alone cannot prove that a
// later simulator tick or page timer will not come. So each check keeps its old wait as a minimum and then waits for
// a barrier that proves everything already on its way has arrived:
// - `serverQuiet`: for what a test's LiveClient sees. Asks the object store for its sequence number now (`get-objects`
//   answers with it) and waits until the subscription has been brought up to it: every change the store had
//   applied is then in `live.events`. Nothing is changed.
// - `pageQuiet`: for what the page sends. A marker request through the page's own connection (the ITA probe's
//   `ctx.changes.submit`): a delete of an id that no object has, rejected, so nothing changes. Its answer comes after
//   the answers to everything the page sent before it, and the page has run its own code up to then. The probe must
//   be installed (`withM0(..., { probe: true })`). With `marker: false` (no probe, or not a change request, e.g. a new
//   tab or an image request): a task in the page after the wait.
import type { Page } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { ALL, type LiveClient } from './live.mjs';

const BARRIER_TIMEOUT_MS = 30_000;

/** The entity id of `pageQuiet`'s marker: no object has it. */
export const MARKER_ID = '01900000-0000-7000-8000-0000000eba11';

/** Whether a change request is `pageQuiet`'s marker (to leave it out of what a page sent). */
export function isMarker(request: { entityId?: string } | undefined): boolean {
  return request?.entityId === MARKER_ID;
}

/** Waits `minimumMs`, then until `live`'s subscription `id` has every change the object store had applied by then. */
export async function serverQuiet(live: LiveClient, minimumMs: number, id: string = ALL): Promise<void> {
  if (minimumMs > 0) await new Promise((resolve) => setTimeout(resolve, minimumMs)); // the minimum, kept (owner)
  const answer = await live.getObjects([randomUUID()]);
  if (answer.type !== 'objects') throw new Error(`serverQuiet: the object store did not answer: ${JSON.stringify(answer)}`);
  const target: number = answer.sequenceNo;
  const deadline = Date.now() + BARRIER_TIMEOUT_MS;
  const upTo = () => Math.max(live.sequenceOf(id) ?? -1, live.snapshotSequenceBy.get(id) ?? -1);
  while (upTo() < target) {
    if (Date.now() > deadline) throw new Error(`serverQuiet: subscription ${id} not up to ${target} in time (at ${upTo()})`);
    await live.next((m: { type: string; subscription?: string }) => m.type === 'changes' && m.subscription === id, 500).catch(() => undefined);
  }
}

/**
 * Waits `minimumMs`, then sends the marker through the page's own connection and waits for its answer in the page
 * (or, with `marker: false`, for a task in the page).
 */
export async function pageQuiet(page: Page, minimumMs: number, { marker = true }: { marker?: boolean } = {}): Promise<void> {
  if (minimumMs > 0) await page.waitForTimeout(minimumMs); // the minimum, kept (owner: "Wait, then barrier")
  if (!marker) {
    await page.evaluate(() => new Promise((resolve) => requestAnimationFrame(() => setTimeout(resolve, 0))));
    return;
  }
  const outcome = await page.evaluate(async (entityId) => {
    const probe = (window as unknown as { __itaProbe?: { changes?: { submit(r: unknown): Promise<any> } } }).__itaProbe;
    if (!probe?.changes) throw new Error('pageQuiet needs the ITA probe (withM0(..., { probe: true }))');
    return probe.changes.submit({ entityType: 'object', operation: 'delete', entityId });
  }, MARKER_ID);
  if (outcome?.outcome !== 'rejected') throw new Error(`pageQuiet's marker was not rejected: ${JSON.stringify(outcome)}`);
}
