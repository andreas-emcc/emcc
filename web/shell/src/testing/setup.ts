/**
 * Setup for every shell test. Testing Library's `findBy…` and `waitFor` wait 5 s instead of 1 s:
 * on a loaded machine (a full `tools/test.mjs` run builds and tests the server at the same time)
 * the first render of a large form took just over 1 s.
 *
 * The warm-up: each test file runs in a fresh process, and its first render and its first role or
 * label query compile React's and Testing Library's code first (about 150 ms on an idle machine,
 * seconds under other lanes' load). Done once before the file's tests, that cost no longer falls
 * inside the first test's waits, which timed out under load (the MCA, 2026-11-24).
 */
import { cleanup, configure, fireEvent, render, screen } from '@testing-library/react';
import { createElement } from 'react';
import { beforeAll } from 'vitest';

configure({ asyncUtilTimeout: 5_000 });

beforeAll(async () => {
  if (typeof document === 'undefined') return; // a test file in Node's environment (build/)
  const { container } = render(createElement('form', { 'aria-label': 'Warm-up' },
    createElement('label', null, 'Name', createElement('input', { defaultValue: 'a' })),
    createElement('select', { 'aria-label': 'Choice' }, createElement('option', null, 'One')),
    createElement('details', { open: true }, createElement('summary', null, 'Group'), createElement('button', { type: 'button' }, 'Save'))));
  fireEvent.change(screen.getByLabelText('Name'), { target: { value: 'b' } });
  screen.getByRole('combobox', { name: 'Choice' });
  await screen.findByRole('button', { name: 'Save' });
  screen.getByText('Group');
  container.remove();
  cleanup();
}, 60_000);
