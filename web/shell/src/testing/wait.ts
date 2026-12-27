import { fireEvent, waitFor } from '@testing-library/react';
import { expect } from 'vitest';

/**
 * Clicks a button once it is on. For a settings form's Save and "Save item": they are off until the form has counted
 * the edit through the drafts store, and the form joins that store in an effect of the render that drew its fields. A
 * test finds those fields (`findBy…`) as soon as they are in the page, which can be before that effect has run; an edit
 * made then is counted a moment later, and a click made at once falls on a button that is still off and does nothing.
 * The test then waits for a save that never comes, however long it waits (found under load, 2026-12-08 and 2026-12-19).
 */
export async function clickWhenOn(button: HTMLButtonElement): Promise<void> {
  await waitFor(() => { expect(button.disabled).toBe(false); });
  fireEvent.click(button);
}
