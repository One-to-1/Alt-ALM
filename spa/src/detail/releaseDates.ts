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

/** One cycle of a "Multiple New Cycles" plan, with its window problem (null when it fits). */
export interface PlannedCycle {
  name: string
  start: string
  end: string
  problem: string | null
}

/**
 * ALM's "Multiple New Cycles" (Releases toolbar; gap list): `count` back-to-back cycles of `days` days each, from
 * `start`, named "<prefix> 1".."<prefix> N". Each is checked against the release window exactly as a single cycle is,
 * so a plan that runs past the release says which cycle does, before anything is written.
 */
export function planCycles(
  prefix: string,
  count: number,
  start: string,
  days: number,
  releaseStart: string,
  releaseEnd: string,
): PlannedCycle[] {
  if (!isDate(start) || !Number.isInteger(count) || count < 1 || !Number.isInteger(days) || days < 1) return []
  const out: PlannedCycle[] = []
  let from = start
  for (let i = 1; i <= count; i++) {
    const to = addDays(from, days - 1)
    const name = `${prefix.trim()} ${i}`
    out.push({ name, start: from, end: to, problem: releaseWindowProblem(from, to, releaseStart, releaseEnd) })
    from = addDays(to, 1)
  }
  return out
}

/** Where a new plan should start: the day after the latest cycle, else the release's own start. */
export function nextCycleStart(cycleEnds: string[], releaseStart: string): string {
  const last = cycleEnds.filter(isDate).sort().at(-1)
  return last ? addDays(last, 1) : releaseStart
}

/** Whole days from `start` to `end` inclusive; 0 when either is not a date or the range is inverted. */
export function daysBetween(start: string, end: string): number {
  if (!isDate(start) || !isDate(end) || start > end) return 0
  return Math.round((Date.parse(`${end}T00:00:00Z`) - Date.parse(`${start}T00:00:00Z`)) / 86_400_000) + 1
}

/** `yyyy-MM-dd` plus n days, in UTC so no zone or daylight-saving shift moves the date. */
export function addDays(date: string, n: number): string {
  const t = new Date(`${date}T00:00:00Z`)
  t.setUTCDate(t.getUTCDate() + n)
  return t.toISOString().slice(0, 10)
}
