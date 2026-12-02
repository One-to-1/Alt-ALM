/** P6 #177: reading a record's version-control state from its fields. */

/** The first non-empty value among `names`, or ''. */
export function vcField(values: Record<string, string[]>, ...names: string[]): string {
  return names.map((n) => values[n]?.[0] ?? '').find((v) => v !== '') ?? ''
}

/** Whether a record is under version control at all - ALM fills `vc-status` only in a version-controlled project. */
export function isVersioned(values: Record<string, string[]>): boolean {
  return vcField(values, 'vc-status') !== ''
}

/** Under version control and checked in: the state in which Alt-ALM does not offer Edit (check out first). */
export function vcCheckedIn(values: Record<string, string[]>): boolean {
  return vcField(values, 'vc-status') === 'Checked_In'
}
