import { allocate, computeSplit, MAX_SHARE_WEIGHT, MAX_TOTAL_PAISE, SplitError, SplitType, validatePayers } from '../../src/domain/split';
import { rng } from '../support/random';

const ids = (n: number) => Array.from({ length: n }, (_, i) => `m${i}`);

describe('computeSplit', () => {
  it('equal split hands remainder to the first members', () => {
    expect(computeSplit(1000, 'equal', ids(3).map((memberId) => ({ memberId })))).toEqual([
      { memberId: 'm0', sharePaise: 334 },
      { memberId: 'm1', sharePaise: 333 },
      { memberId: 'm2', sharePaise: 333 },
    ]);
  });

  it('exact split must sum to total; missing values count as zero', () => {
    expect(computeSplit(100, 'exact', [{ memberId: 'a', value: 100 }, { memberId: 'b' }])).toEqual([
      { memberId: 'a', sharePaise: 100 },
      { memberId: 'b', sharePaise: 0 },
    ]);
    expect(() =>
      computeSplit(100, 'exact', [
        { memberId: 'a', value: 50 },
        { memberId: 'b', value: 49 },
      ]),
    ).toThrow(SplitError);
  });

  it('rejects bad values with the shared error codes', () => {
    const code = (fn: () => unknown) => {
      try {
        fn();
      } catch (e) {
        return (e as SplitError).code;
      }
      return 'none';
    };
    expect(code(() => computeSplit(100, 'exact', [{ memberId: 'a', value: -100 }]))).toBe('negative_weight');
    expect(code(() => computeSplit(100, 'shares', [{ memberId: 'a', value: 1.5 }]))).toBe('invalid_value');
    expect(code(() => computeSplit(100, 'shares', [{ memberId: 'a', value: MAX_SHARE_WEIGHT + 1 }]))).toBe('overflow');
    expect(code(() => computeSplit(100, 'percent', [{ memberId: 'a', value: 10001 }]))).toBe('overflow');
    expect(code(() => computeSplit(100, 'shares', [{ memberId: 'a' }]))).toBe('zero_weights');
    expect(code(() => computeSplit(1.5, 'equal', [{ memberId: 'a' }]))).toBe('invalid_value');
    expect(code(() => computeSplit(MAX_TOTAL_PAISE + 1, 'equal', [{ memberId: 'a' }]))).toBe('overflow');
    expect(code(() => computeSplit(-1, 'equal', [{ memberId: 'a' }]))).toBe('negative_total');
    expect(code(() => allocate(100, ['a'], 'shares', { b: 1 }))).toBe('unknown_member');
    // Validation order matches Kotlin: duplicates are reported before a bad total.
    expect(code(() => computeSplit(-1, 'equal', [{ memberId: 'a' }, { memberId: 'a' }]))).toBe('duplicate_member');
  });

  it('validates payers', () => {
    expect(() => validatePayers(100, [{ memberId: 'a', paidPaise: 60 }, { memberId: 'b', paidPaise: 40 }])).not.toThrow();
    for (const bad of [[], [{ memberId: 'a', paidPaise: 99 }], [{ memberId: 'a', paidPaise: 50 }, { memberId: 'a', paidPaise: 50 }], [{ memberId: 'a', paidPaise: -1 }, { memberId: 'b', paidPaise: 101 }]]) {
      expect(() => validatePayers(100, bad)).toThrow(expect.objectContaining({ code: 'bad_payers' }));
    }
  });

  it('property: shares always sum exactly to the total and differ from the ideal by under 1 paisa', () => {
    const r = rng(42);
    const types: SplitType[] = ['equal', 'percent', 'shares'];
    for (let i = 0; i < 2000; i++) {
      const n = r.int(1, 12);
      const total = r.int(1, 10_000_000);
      const type = r.pick(types);
      let values: number[];
      if (type === 'equal') values = Array(n).fill(1);
      else if (type === 'shares') {
        values = Array.from({ length: n }, () => r.int(0, 10));
        if (!values.some((v) => v > 0)) values[0] = 1;
      } else {
        values = Array(n).fill(0);
        let left = 10000;
        for (let k = 0; k < n - 1; k++) {
          values[k] = r.int(0, left);
          left -= values[k];
        }
        values[n - 1] = left;
      }
      const inputs = ids(n).map((memberId, k) => ({ memberId, value: type === 'equal' ? undefined : values[k] }));
      const out = computeSplit(total, type, inputs);
      expect(out.reduce((a, s) => a + s.sharePaise, 0)).toBe(total);
      const W = values.reduce((a, b) => a + b, 0);
      out.forEach((s, k) => {
        const ideal = (total * values[k]) / W;
        expect(Math.abs(s.sharePaise - ideal)).toBeLessThan(1 + 1e-6);
        if (values[k] === 0) expect(s.sharePaise).toBe(0);
      });
    }
  });
});
