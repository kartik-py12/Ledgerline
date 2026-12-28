/**
 * Builds a UPI deep link for the payer's own UPI app. The server never moves
 * money: the payer confirms the payment in their app, then records a
 * settlement here.
 */
export const VPA_PATTERN = /^[a-zA-Z0-9][a-zA-Z0-9._-]{1,255}@[a-zA-Z][a-zA-Z0-9]{1,63}$/;

export function formatRupees(paise: number): string {
  if (!Number.isSafeInteger(paise) || paise < 0) throw new Error('amount must be non-negative integer paise');
  const rupees = Math.floor(paise / 100);
  const p = paise % 100;
  return `${rupees}.${p.toString().padStart(2, '0')}`;
}

export interface UpiLinkInput {
  vpa: string;
  payeeName: string;
  amountPaise: number;
  note?: string;
}

/** upi://pay?pa=<vpa>&pn=<name>&am=<rupees.paise>&tn=<note>&cu=INR */
export function buildUpiLink(input: UpiLinkInput): string {
  if (!VPA_PATTERN.test(input.vpa)) throw new Error('invalid VPA');
  if (input.amountPaise <= 0) throw new Error('amount must be positive');
  const clean = (s: string, max: number) =>
    s
      // eslint-disable-next-line no-control-regex
      .replace(/[\u0000-\u001f\u007f]/g, ' ')
      .replace(/\s+/g, ' ')
      .trim()
      .slice(0, max);
  const params: [string, string][] = [
    ['pa', input.vpa],
    ['pn', clean(input.payeeName, 50) || 'Ledgerline user'],
    ['am', formatRupees(input.amountPaise)],
  ];
  const note = clean(input.note ?? '', 50);
  if (note) params.push(['tn', note]);
  params.push(['cu', 'INR']);
  // The VPA is validated to [A-Za-z0-9._-@], so it goes in unencoded: some UPI apps reject %40.
  return 'upi://pay?' + params.map(([k, v]) => `${k}=${k === 'pa' ? v : encodeURIComponent(v)}`).join('&');
}
