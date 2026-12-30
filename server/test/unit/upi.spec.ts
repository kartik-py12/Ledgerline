import { buildUpiLink, formatRupees } from '../../src/domain/upi';

describe('UPI link', () => {
  it('formats rupees from paise', () => {
    expect(formatRupees(0)).toBe('0.00');
    expect(formatRupees(5)).toBe('0.05');
    expect(formatRupees(25000)).toBe('250.00');
    expect(formatRupees(123456)).toBe('1234.56');
    expect(() => formatRupees(-1)).toThrow();
  });

  it('builds a upi://pay intent with pa, pn, am, tn, cu=INR', () => {
    const url = buildUpiLink({ vpa: 'chai.wala@okaxis', payeeName: 'Asha Verma', amountPaise: 25050, note: 'Goa trip' });
    expect(url).toBe('upi://pay?pa=chai.wala@okaxis&pn=Asha%20Verma&am=250.50&tn=Goa%20trip&cu=INR');
  });

  it('encodes awkward characters and strips control characters', () => {
    const url = buildUpiLink({ vpa: 'a.b@ybl', payeeName: 'R&D\n=Team', amountPaise: 1, note: 'x&y=z?' });
    const q = new URLSearchParams(url.split('?')[1]);
    expect(q.get('pn')).toBe('R&D =Team');
    expect(q.get('tn')).toBe('x&y=z?');
    expect(q.get('am')).toBe('0.01');
    expect(q.get('cu')).toBe('INR');
  });

  it('omits an empty note and rejects bad input', () => {
    expect(buildUpiLink({ vpa: 'a.b@ybl', payeeName: 'A', amountPaise: 100 })).not.toContain('tn=');
    expect(() => buildUpiLink({ vpa: 'not-a-vpa', payeeName: 'A', amountPaise: 100 })).toThrow();
    expect(() => buildUpiLink({ vpa: 'a@b&x=1', payeeName: 'A', amountPaise: 100 })).toThrow();
    expect(() => buildUpiLink({ vpa: 'a.b@ybl', payeeName: 'A', amountPaise: 0 })).toThrow();
  });
});
