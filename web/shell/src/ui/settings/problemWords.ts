/**
 * The server's schema problems in the form's own words (the UXA's U1, M11): ECore sends the validator's text, such as
 * "must be at least 1 characters long", and the form says it as its own hints do. A text it does not know stays as
 * it is. A pattern's problem is left to the text field, which has the schema's example (`plainProblem`).
 */

/** What the form says for a required text left empty, as it says "Required: choose one." for a choice. */
export const EMPTY = 'Required: fill it in.';

const kinds: Readonly<Record<string, string>> = {
  integer: 'Not a whole number.',
  number: 'Not a number.',
  string: 'Not a text.',
  boolean: 'Not yes or no.',
  array: 'Not a list.',
  object: 'Not a group of fields.',
};

const formats: Readonly<Record<string, string>> = {
  hostname: 'a host name',
  'idn-hostname': 'a host name',
  ipv4: 'an IPv4 address',
  ipv6: 'an IPv6 address',
  uri: 'an address (URI)',
  'uri-reference': 'an address (URI)',
  email: 'an e-mail address',
  date: 'a date',
  'date-time': 'a date and time',
  time: 'a time',
  duration: 'a duration',
  uuid: 'an id (UUID)',
};

const rules: readonly (readonly [RegExp, (n: string) => string])[] = [
  [/^must be at least (\d+) characters long$/, (n) => (n === '1' ? EMPTY : `At least ${n} characters.`)],
  [/^must be at most (\d+) characters long$/, (n) => `At most ${n} characters.`],
  [/^must have a minimum value of (\S+)$/, (n) => `At least ${n}.`],
  [/^must have a maximum value of (\S+)$/, (n) => `At most ${n}.`],
  [/^must have an exclusive minimum value of (\S+)$/, (n) => `More than ${n}.`],
  [/^must have an exclusive maximum value of (\S+)$/, (n) => `Less than ${n}.`],
  [/^must have at least (\d+) items but found \d+$/, (n) => `At least ${n} ${n === '1' ? 'item' : 'items'}.`],
  [/^must have at most (\d+) items but found \d+$/, (n) => `At most ${n} ${n === '1' ? 'item' : 'items'}.`],
  [/^must have only unique items in the array$/, () => 'Each item only once.'],
  [/^does not have a value in the enumeration /, () => 'Not one of the choices.'],
  [/^must be the constant value /, () => 'Not the value this field must have.'],
  [/^\w+ found, (\w+) expected$/, (n) => kinds[n] ?? 'Not of the expected kind.'],
  [/^does not match the (\S+) pattern must be a valid /, (n) => `Not ${formats[n] ?? 'in the expected form'}.`],
];

/** One problem in the form's words. */
export function inFormWords(problem: string): string {
  for (const [pattern, words] of rules) {
    const m = problem.match(pattern);
    if (m !== null) return words(m[1] ?? '');
  }
  return problem;
}

/** A field's problems as it shows them: an empty required text says only that, not also that it lacks a form. */
export function fieldProblems(problems: readonly string[]): readonly string[] {
  const unique = [...new Set(problems)];
  return unique.includes(EMPTY) ? [EMPTY] : unique;
}
