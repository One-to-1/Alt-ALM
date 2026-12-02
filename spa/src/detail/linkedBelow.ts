/**
 * Probe 54: asked for the defect links of a TEST INSTANCE, ALM also returns those of its runs and their steps;
 * asked for a RUN's, also those of its steps - each row still saying where it really is (`second-endpoint-type`).
 * Such a row is shown, because stock ALM shows it, but it belongs to the record below: unlinking it here would
 * remove a link from a run step while the user believes they are unlinking the run.
 */
const ROLLUP_OWNER_TYPE: Record<string, string> = { 'test-instances': 'test-instance', runs: 'run' }

/** The type of the lower record a rolled-up link row belongs to, or null for a row of the record itself. */
export function linkedBelow(
  linkCollection: string,
  ownerCollection: string,
  row: { values: Record<string, string[]> },
): string | null {
  const own = ROLLUP_OWNER_TYPE[ownerCollection]
  if (linkCollection !== 'defect-links' || !own) return null
  const type = row.values['second-endpoint-type']?.[0]
  return type && type !== own ? type : null
}
