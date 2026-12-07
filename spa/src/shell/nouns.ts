/**
 * The words a person reads for a collection: "test set", not `test-sets` (critique 2026-12-04: internals leaked into
 * the UI as `test-sets`, `req-traces`). Collection keys are ALM's REST names and stay in code and URLs only.
 */
const NAMED: Readonly<Record<string, [singular: string, plural: string]>> = {
  'req-traces': ['traceability link', 'traceability links'],
  'requirement-coverages': ['coverage link', 'coverage links'],
  'release-cycles': ['cycle', 'cycles'],
  'test-instances': ['test instance', 'test instances'],
  'test-parameters': ['parameter', 'parameters'],
  'design-steps': ['design step', 'design steps'],
  'bpm-folders': ['business model folder', 'business model folders'],
}

export function recordNoun(collection: string, plural = false): string {
  const named = NAMED[collection]
  if (named) return plural ? named[1] : named[0]
  const words = collection.replace(/-/g, ' ')
  if (plural) return words
  return words.endsWith('s') ? words.slice(0, -1) : words
}

/** "Test set" - for the start of a line. */
export function capitalised(text: string): string {
  return text.charAt(0).toUpperCase() + text.slice(1)
}
