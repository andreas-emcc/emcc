// @vitest-environment jsdom
// SDK 1.13.0 (CR-0062 part 2, owner APR A): Button's accessible name, `label`.
import { cleanup, render } from '@testing-library/react';
import { afterEach, describe, expect, it } from 'vitest';
import { Button, SDK_VERSION, satisfies } from '../src/index.ts';

afterEach(cleanup);

describe('Button label (SDK 1.13.0)', () => {
  it('names two buttons with the same text apart, and leaves a button without label named by its text', () => {
    const page = render(
      <>
        <Button label="Use selection as the platform">Use selection</Button>
        <Button label="Use selection as the target">Use selection</Button>
        <Button>Plain</Button>
      </>,
    );
    const platform = page.getByRole('button', { name: 'Use selection as the platform' });
    const target = page.getByRole('button', { name: 'Use selection as the target' });
    expect(platform).not.toBe(target);
    expect(platform.textContent).toBe('Use selection');
    expect(platform.getAttribute('aria-label')).toBe('Use selection as the platform');
    const plain = page.getByRole('button', { name: 'Plain' });
    expect(plain.hasAttribute('aria-label')).toBe(false);
  });

  it('is in SDK 1.13.0 and every later 1.x', () => {
    expect(satisfies('^1.13.0', SDK_VERSION)).toBe(true);
  });
});
