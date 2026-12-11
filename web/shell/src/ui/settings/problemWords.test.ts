import { describe, expect, it } from 'vitest';
import { EMPTY, fieldProblems, inFormWords } from './problemWords.ts';

describe('the validator\'s problems in the form\'s words (the UXA\'s U1, M11)', () => {
  it.each([
    ['must be at least 1 characters long', EMPTY],
    ['must be at least 3 characters long', 'At least 3 characters.'],
    ['must be at most 40 characters long', 'At most 40 characters.'],
    ['must have a minimum value of 1', 'At least 1.'],
    ['must have a maximum value of 65535', 'At most 65535.'],
    ['must have an exclusive minimum value of 0', 'More than 0.'],
    ['must have at least 1 items but found 0', 'At least 1 item.'],
    ['must have only unique items in the array', 'Each item only once.'],
    ['does not have a value in the enumeration ["udp", "tcp"]', 'Not one of the choices.'],
    ['string found, integer expected', 'Not a whole number.'],
    ['does not match the hostname pattern must be a valid RFC 1123 host name', 'Not a host name.'],
    ['does not match the regex pattern ^[A-Z]{2}$', 'does not match the regex pattern ^[A-Z]{2}$'],
    ['something new', 'something new'],
  ])('%s', (problem, words) => {
    expect(inFormWords(problem)).toBe(words);
  });

  it('shows an empty required text only as that', () => {
    expect(fieldProblems(['Not in the expected form.', EMPTY])).toEqual([EMPTY]);
    expect(fieldProblems(['At least 1.', 'At least 1.'])).toEqual(['At least 1.']);
  });
});
