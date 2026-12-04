import type { Census } from '../api/client.ts'

/**
 * The census columns, in the BFF's order (HomeService.CENSUS), with ALM's own module words. A collection the server
 * returns that is not listed here still renders, after these, under its wire name - the server is the authority on
 * what was counted, this list only on how to say it.
 */
export const CENSUS_LABELS: Record<string, string> = {
  requirements: 'Requirements',
  tests: 'Tests',
  'test-sets': 'Test sets',
  'test-instances': 'Test instances',
  runs: 'Runs',
  defects: 'Defects',
  releases: 'Releases',
  'release-cycles': 'Cycles',
  'test-folders': 'Test folders',
  'test-set-folders': 'Test set folders',
  'requirement-coverages': 'Coverage links',
  'defect-links': 'Defect links',
  'req-traces': 'Traces',
}

export function censusColumns(censuses: Census[]): string[] {
  const known = Object.keys(CENSUS_LABELS)
  const extra = new Set<string>()
  for (const c of censuses) {
    for (const k of [...Object.keys(c.counts), ...Object.keys(c.errors)]) if (!known.includes(k)) extra.add(k)
  }
  return [...known, ...[...extra].sort()]
}

/** The file a census exports to, and the only shape a comparison accepts. */
export interface CensusFile {
  kind: 'alt-alm-census'
  version: 1
  exportedAt: string
  censuses: Census[]
}

export function toFile(censuses: Census[], now: Date = new Date()): CensusFile {
  return { kind: 'alt-alm-census', version: 1, exportedAt: now.toISOString(), censuses }
}

/**
 * Reads a census file back. Refuses anything else with a reason a person can act on, rather than comparing against
 * a file that only looks right: a wrong baseline produces confident, wrong deltas.
 */
export function parseFile(text: string): CensusFile {
  let data: unknown
  try {
    data = JSON.parse(text)
  } catch {
    throw new Error('That file is not JSON.')
  }
  const f = data as Partial<CensusFile>
  if (!f || f.kind !== 'alt-alm-census') throw new Error('That file is not an Alt-ALM census export.')
  if (f.version !== 1) throw new Error(`That census file is version ${String(f.version)}; this page reads version 1.`)
  if (!Array.isArray(f.censuses)) throw new Error('That census file holds no censuses.')
  for (const c of f.censuses) {
    if (!c || typeof c.project !== 'string' || typeof c.counts !== 'object' || c.counts === null) {
      throw new Error('That census file has an entry without a project and counts.')
    }
  }
  return {
    kind: 'alt-alm-census',
    version: 1,
    exportedAt: String(f.exportedAt ?? ''),
    censuses: f.censuses.map((c) => ({ ...c, errors: c.errors ?? {}, readAt: c.readAt ?? '' })),
  }
}

/**
 * Now minus then, for one cell. Null when either side has no count - a delta against a missing number would be
 * invented. Zero is a real answer ("unchanged") and is returned as 0.
 */
export function delta(now: Census | undefined, then: Census | undefined, collection: string): number | null {
  const a = now?.counts[collection]
  const b = then?.counts[collection]
  if (typeof a !== 'number' || typeof b !== 'number') return null
  return a - b
}
