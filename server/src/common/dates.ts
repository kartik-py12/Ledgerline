/** Today's date in India (the app's display zone) as YYYY-MM-DD. */
export function todayIst(now = new Date()): string {
  const ist = new Date(now.getTime() + 330 * 60_000);
  return ist.toISOString().slice(0, 10);
}
