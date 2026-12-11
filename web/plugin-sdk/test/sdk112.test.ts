import { describe, expect, it } from 'vitest';
import {
  MAX_CONDITION_DEPTH, settingsConditionHolds, settingsConditionProblem, settingsHintsProblem,
  type RejectionCode, type SettingsCondition, type SettingsSchema,
} from '../src/index.ts';
import { createFakeContext } from '../src/testing/index.ts';

/**
 * SDK 1.12.0, CR-0061 (owner AOQ A, AOR A, AOS A; 2026-12-07): the condition check exported (part 2) and
 * the store's new refusal `STORE_UNAVAILABLE` (part 4, ADR-0068).
 */
const leaf = (property: string, ...values: (string | number | boolean)[]): SettingsCondition => ({ property, in: values });
const properties: Record<string, SettingsSchema> = {
  mode: { enum: ['tcp-client', 'tcp-server', 'udp'], default: 'tcp-client' },
  direction: { enum: ['in', 'out'], default: 'in' },
  port: { type: 'integer' },
};

describe('settingsConditionProblem (CR-0061 part 2)', () => {
  const cases: [unknown, string | undefined][] = [
    [leaf('mode', 'udp'), undefined],
    [{ anyOf: [leaf('mode', 'tcp-client'), { allOf: [leaf('mode', 'udp'), leaf('direction', 'out')] }] }, 'port'],
    [{ allOf: [leaf('mode', 'udp'), leaf('nope', 'x')] }, undefined],
    [{ allOf: [leaf('mode', 'udp'), leaf('port', 1)] }, 'port'],
    [{ allOf: [leaf('mode', 'udp')] }, undefined],
    [{ property: 'mode', in: [] }, undefined],
    [{ anyOf: [leaf('mode', 'a'), { allOf: [leaf('mode', 'b'), { anyOf: [leaf('direction', 'in'), leaf('direction', 'out')] }] }] }, undefined],
    ['udp', undefined],
  ];

  it('gives why not, in the hints check\'s words after the key', () => {
    expect(settingsConditionProblem(leaf('mode', 'udp'), properties)).toBeNull();
    expect(settingsConditionProblem({ allOf: [leaf('mode', 'udp'), leaf('nope', 'x')] }, properties)).toBe('allOf/1 names nope, not a sibling');
    expect(settingsConditionProblem({ allOf: [leaf('mode', 'udp'), leaf('port', 1)] }, properties, 'port')).toBe('allOf/1 names the field itself');
    expect(settingsConditionProblem({ allOf: [leaf('mode', 'udp')] }, properties)).toBe('needs 2 to 8 conditions in allOf');
    expect(settingsConditionProblem({ property: 'mode', in: [] }, properties)).toBe('needs 1 to 32 values in in');
    expect(settingsConditionProblem('udp', properties)).toBe('is not an object');
    const deep = cases[6]![0];
    expect(settingsConditionProblem(deep, properties)).toBe(`anyOf/1/allOf/1 nests deeper than ${MAX_CONDITION_DEPTH} levels`);
    const hints = settingsHintsProblem({ type: 'object', properties: { ...properties, port: { type: 'integer', 'x-emc2': { visibleWhen: deep as never } } } });
    expect(hints).toBe(`/properties/port/x-emc2: visibleWhen ${settingsConditionProblem(deep, properties, 'port')}`);
  });

  it('is null exactly when settingsConditionHolds can use the condition', () => {
    for (const [condition, self] of cases) {
      const problem = settingsConditionProblem(condition, properties, self);
      const holds = settingsConditionHolds(condition, { mode: 'udp', direction: 'out' }, properties, self);
      expect(holds === null, JSON.stringify(condition)).toBe(problem !== null);
    }
  });
});

describe('STORE_UNAVAILABLE (CR-0061 part 4)', () => {
  it('is a rejection code, and the fake store can answer with it', async () => {
    const code: RejectionCode = 'STORE_UNAVAILABLE';
    const ctx = createFakeContext();
    ctx.answerWith((r) => ({
      outcome: 'rejected',
      rejection: { requestId: r.requestId, entityType: r.entityType, operation: r.operation, entityId: r.entityId, code, message: 'The object store cannot save changes now.', at: '2026-12-07T09:00:00.000Z' },
    }));
    const outcome = await ctx.changes.submit({ entityType: 'layer', operation: 'delete', entityId: '0193a1b2-4c5d-7e6f-8a00-1b2c3d4e5f72' });
    expect(outcome.outcome === 'rejected' && outcome.rejection.code).toBe('STORE_UNAVAILABLE');
  });
});
