import type { AnalysisFolder } from '../api/client.ts'

/**
 * ALM's analysis and dashboard folders share one shape (probes 61, 65): roots at parent -1, and `logicalName`
 * `hp.analysis.public` / `hp.analysis.private` mark the two a user browses. Every other `hp.*` root is ALM's own
 * (a module's Analysis menu, the built-in reports).
 */

/** The KIND names as the stock Analysis View labels them. */
const KIND: Record<string, string> = {
  SummaryGraph: 'Summary graph',
  ProgressGraph: 'Progress graph',
  TrendGraph: 'Trend graph',
  AgeGraph: 'Age graph',
  TemplateBasedReport: 'Project report',
}

export function kindOf(item: { subType: string | null; type?: string | null }): string {
  return (item.subType && KIND[item.subType]) || item.subType || item.type || 'Item'
}

/** The pseudo-folder ALM's own roots are gathered under. Not an id ALM uses (its ids are numbers). */
export const SYSTEM = 'system'

const USER_ROOTS = new Set(['hp.analysis.public', 'hp.analysis.private'])

/** Folders whose parent is not itself a folder - ALM roots them at -1, and the tree should not care which. */
function roots(folders: AnalysisFolder[]): AnalysisFolder[] {
  const ids = new Set(folders.map((f) => f.id))
  return folders.filter((f) => !f.parentId || !ids.has(f.parentId))
}

/**
 * Public and Private, first. A root with no logical name is a user's own and also belongs here - only ALM's named
 * system roots go under "Built-in menus and reports".
 */
export function userRoots(folders: AnalysisFolder[]): AnalysisFolder[] {
  return roots(folders).filter((f) => !f.logicalName || USER_ROOTS.has(f.logicalName))
}

export function systemRoots(folders: AnalysisFolder[]): AnalysisFolder[] {
  return roots(folders).filter((f) => f.logicalName !== null && !USER_ROOTS.has(f.logicalName))
}

/** Children by parent id, each list sorted by name. */
export function index<L extends { name: string | null; parentId: string | null }>(
  folders: AnalysisFolder[],
  leaves: L[],
): Map<string, { folders: AnalysisFolder[]; leaves: L[] }> {
  const map = new Map<string, { folders: AnalysisFolder[]; leaves: L[] }>()
  const slot = (id: string) => {
    let s = map.get(id)
    if (!s) map.set(id, (s = { folders: [], leaves: [] }))
    return s
  }
  for (const f of folders) if (f.parentId) slot(f.parentId).folders.push(f)
  for (const l of leaves) if (l.parentId) slot(l.parentId).leaves.push(l)
  const byName = (a: { name: string | null }, b: { name: string | null }) => (a.name ?? '').localeCompare(b.name ?? '')
  for (const s of map.values()) {
    s.folders.sort(byName)
    s.leaves.sort(byName)
  }
  return map
}
