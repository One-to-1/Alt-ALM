import type { Choice } from '../api/client.ts'

/**
 * The manual runner's result keys (gap list, matrix #93 - the stock web runner is keyboard-driven). Alt-ALM's own
 * binding: ALM's exact keys are UNVERIFIED (the survey confirmed the scheme, not each key), so these are documented
 * where they are used and on the "?" sheet rather than presented as ALM's.
 *
 * A key applies only when the project's run-step status list has that status - matched on the value or label,
 * ignoring case - so a customised list never gets a key that writes a value ALM would refuse.
 */
const RESULT_KEYS: readonly (readonly [string, string])[] = [
  ['p', 'passed'],
  ['f', 'failed'],
  ['b', 'blocked'],
  ['n', 'n/a'],
]

export interface ResultKey {
  key: string
  choice: Choice
}

/** The result keys this project's status list supports, in P F B N order. */
export function resultKeys(choices: Choice[]): ResultKey[] {
  const out: ResultKey[] = []
  for (const [key, status] of RESULT_KEYS) {
    const choice = choices.find(
      (c) => c.value.trim().toLowerCase() === status || c.label.trim().toLowerCase() === status,
    )
    if (choice) out.push({ key, choice })
  }
  return out
}

/** Where focus starts: the first step with no result yet, else the first step. */
export function firstOpenStep(statuses: string[]): number {
  const i = statuses.findIndex((s) => s === '' || s.toLowerCase() === 'no run')
  return i < 0 ? 0 : i
}
