/**
 * What colour a status says (critique 2026-12-04: status had a visual language in the detail pane and none in the
 * grids). Colour only reinforces the WORD, never replaces it (alt-alm-ui §6).
 *
 * Keyed on values, not on fields: the vocabulary is ALM's own execution status (runs, test instances, a test's
 * execution status, a requirement's direct cover status) and its default defect lifecycle. A project that renamed or
 * added a value gets a neutral badge for it - a guessed tone would be worse than none.
 */
export type StatusTone = 'pass' | 'fail' | 'warn' | 'info' | 'neutral'

const TONES: Readonly<Record<string, StatusTone>> = {
  passed: 'pass',
  failed: 'fail',
  blocked: 'warn',
  'not completed': 'warn',
  'no run': 'neutral',
  'n/a': 'neutral',
  'not covered': 'neutral',
  new: 'info',
  open: 'warn',
  reopen: 'warn',
  fixed: 'pass',
  closed: 'neutral',
  rejected: 'neutral',
}

export const TONE_CLASS: Readonly<Record<StatusTone, string>> = {
  pass: 'badge-yes',
  fail: 'badge-error',
  warn: 'badge-ro',
  info: 'badge-info',
  neutral: '',
}

export function statusTone(value: string): StatusTone {
  return TONES[value.trim().toLowerCase()] ?? 'neutral'
}

/**
 * A grid column that holds a status: a LIST field whose label says so. The label is the project's own metadata, so a
 * customised "Bug Status" or "Exec Status" qualifies with no field names in the code. List fields only: live metadata
 * (2026-12-07) has a free-text String labelled "...dependencies status" on every test, which is not a status.
 */
export function isStatusColumn(column: { type: string; name: string; label: string }): boolean {
  return column.type === 'LOOKUP_LIST' && /status/i.test(column.label || column.name)
}
