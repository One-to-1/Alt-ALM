/**
 * The release-window rule for a cycle or a milestone (P3, #141/#142), checked before ALM is asked.
 *
 * ALM enforces it server-side, but answers a violation with an HTTP **500** (probes 5 and 43) — which the BFF
 * must treat as "outcome unknown" and verify. Checking first turns that into an inline message. The rule is
 * exactly ALM's and no stricter: probe 43 found containment **inclusive** (a cycle equal to the release window,
 * and a one-day cycle, both 201), so a date ON a bound is allowed here too.
 *
 * ⚠️ start ≤ end is Alt-ALM's own rule — what ALM does with an inverted range over REST is UNVERIFIED. It is
 * kept because a cycle that ends before it starts cannot mean anything; if ALM is ever shown to accept one,
 * this is the line to revisit.
 *
 * Dates are ALM's wire format, `yyyy-MM-dd`, which compares correctly as a string.
 */
export function releaseWindowProblem(
  start: string,
  end: string,
  releaseStart: string,
  releaseEnd: string,
): string | null {
  if (!start || !end) return 'Both dates are required.'
  if (!isDate(start) || !isDate(end)) return 'Dates must be in the form yyyy-mm-dd.'
  if (start > end) return 'The start date is after the end date.'
  if (releaseStart && start < releaseStart) return `It starts before the release does (${releaseStart}).`
  if (releaseEnd && end > releaseEnd) return `It ends after the release does (${releaseEnd}).`
  return null
}

function isDate(s: string): boolean {
  return /^\d{4}-\d{2}-\d{2}$/.test(s)
}
