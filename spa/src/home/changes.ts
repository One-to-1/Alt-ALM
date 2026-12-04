import type { HomeChange, HomeMark, HomeMarker } from '../api/client.ts'

/**
 * What changed in one collection between a marker and now (P7b). Pure, so the rules are testable:
 *
 *  - added   = ids now that the marker did not have
 *  - deleted = ids the marker had that are gone (REST cannot read deletions, so this is the only way to know)
 *  - changed = rows modified at or after the mark that the marker already had - except a row still carrying exactly
 *              the marked timestamp and listed in `atMark`: that is the change the mark was taken from, not a new one
 *
 * `changedTotal` is ALM's count of rows at or after the mark, which can exceed the rows returned (the BFF caps them);
 * it includes added rows, so the UI shows `changed.length` and says when the list was capped.
 */
export interface CollectionDiff {
  collection: string
  added: string[]
  deleted: string[]
  changed: HomeChange[]
  /** Rows the changes query returned, by id - names for added rows where ALM sent one. */
  names: Map<string, string>
  /** True when ALM matched more rows than were returned, so `changed` may be incomplete. */
  capped: boolean
  /** False: ALM keeps no last-modified here, so edits to existing records cannot be seen at all. */
  tracksModified: boolean
  error: string | null
}

export function diff(before: HomeMark, now: HomeMark, since: { rows: HomeChange[]; total: number } | null): CollectionDiff {
  const was = new Set(before.ids)
  const is = new Set(now.ids)
  const atMark = new Set(before.atMark)
  const names = new Map<string, string>()
  const changed: HomeChange[] = []
  for (const r of since?.rows ?? []) {
    if (!r.id) continue
    if (r.name) names.set(r.id, r.name)
    if (!was.has(r.id)) continue // an addition: counted from the ids
    if (r.lastModified === before.mark && atMark.has(r.id)) continue
    changed.push(r)
  }
  return {
    collection: before.collection,
    added: now.ids.filter((id) => !was.has(id)),
    deleted: before.ids.filter((id) => !is.has(id)),
    changed,
    names,
    capped: since !== null && since.total > since.rows.length,
    tracksModified: before.tracksModified && now.tracksModified,
    error: now.error ?? before.error,
  }
}

const KEY = (project: string) => `alt-alm.home.marker.${project}`

/** The saved marker for a project, or null. Browser storage can be absent or refuse; that just means no marker. */
export function loadMarker(project: string): HomeMarker | null {
  try {
    const raw = window.localStorage.getItem(KEY(project))
    if (!raw) return null
    const m = JSON.parse(raw) as HomeMarker
    return m && Array.isArray(m.collections) ? m : null
  } catch {
    return null
  }
}

/** False when the browser would not keep it (private window, full storage): the UI must say the check is unsaved. */
export function saveMarker(marker: HomeMarker): boolean {
  try {
    window.localStorage.setItem(KEY(marker.project), JSON.stringify(marker))
    return true
  } catch {
    return false
  }
}

export function clearMarker(project: string): void {
  try {
    window.localStorage.removeItem(KEY(project))
  } catch {
    // nothing to clear
  }
}
