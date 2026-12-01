/**
 * A grid's saved view: its field filters and its sort, per project and module (P2 #154–156, #158).
 *
 * ALM keeps this per user in its own client; Alt-ALM has no user model (one shared key, ADR 0004
 * addendum 2), so it lives in this browser's localStorage — the same place the column choice already
 * lives. It is a convenience: a private window or blocked storage simply starts every grid fresh.
 *
 * "Copy/Paste Filter Settings" (#158) is this same object as text, so a view can be handed to a
 * colleague over chat and applied on their machine.
 */

/** What a view holds. `filters` is field name → literal value, ANDed, exactly as the BFF takes them. */
export interface GridView {
  filters: Record<string, string>
  sort: string
  desc: boolean
}

export const DEFAULT_SORT = 'id'
export const EMPTY_VIEW: GridView = { filters: {}, sort: DEFAULT_SORT, desc: false }

/**
 * Characters a filter value cannot carry. ALM's query grammar has no documented escape for them
 * (api-ref §4.1), and the BFF refuses them with a 400 — refusing here says why before a request.
 */
export const FORBIDDEN_FILTER_CHARS = [';', '[', ']', '}']

export function forbiddenCharIn(value: string): string | null {
  return FORBIDDEN_FILTER_CHARS.find((c) => value.includes(c)) ?? null
}

const NS = 'alt-alm.view'
const keyOf = (project: string | null, collection: string) => `${NS}.${project ?? ''}.${collection}`

/** Keeps only well-formed members; anything else in storage or on the clipboard is dropped. */
function sanitize(raw: unknown): GridView | null {
  if (typeof raw !== 'object' || raw === null) return null
  const r = raw as Record<string, unknown>
  const filters: Record<string, string> = {}
  if (typeof r.filters === 'object' && r.filters !== null && !Array.isArray(r.filters)) {
    for (const [field, value] of Object.entries(r.filters as Record<string, unknown>)) {
      if (typeof value === 'string' && value.trim() !== '' && field.trim() !== '' && !forbiddenCharIn(value)) {
        filters[field] = value.trim()
      }
    }
  }
  const sort = typeof r.sort === 'string' && r.sort.trim() !== '' ? r.sort : DEFAULT_SORT
  return { filters, sort, desc: r.desc === true }
}

export function readView(project: string | null, collection: string): GridView {
  try {
    const raw = window.localStorage.getItem(keyOf(project, collection))
    if (raw === null) return EMPTY_VIEW
    return sanitize(JSON.parse(raw)) ?? EMPTY_VIEW
  } catch {
    return EMPTY_VIEW
  }
}

export function writeView(project: string | null, collection: string, view: GridView): void {
  try {
    const key = keyOf(project, collection)
    if (Object.keys(view.filters).length === 0 && view.sort === DEFAULT_SORT && !view.desc) {
      window.localStorage.removeItem(key)
    } else {
      window.localStorage.setItem(key, JSON.stringify(view))
    }
  } catch {
    // The view just will not persist.
  }
}

/** The text "Copy filter settings" produces. Tagged, so a pasted stranger's JSON is recognisable as not ours. */
export function serializeView(collection: string, view: GridView): string {
  return JSON.stringify({ altAlmView: 1, module: collection, ...view })
}

export type PasteResult =
  | { ok: true; view: GridView; dropped: string[] }
  | { ok: false; reason: string }

/**
 * Reads pasted settings back, for THIS module and THIS project's fields.
 *
 * ⚠️ Fields are matched against the columns this project actually has (ADR 0005: field sets are
 * per-project customization). A filter on a field the project lacks would be a 400 for the whole grid,
 * so it is dropped and named instead; a sort on one falls back to the default.
 */
export function parseView(text: string, collection: string, fields: string[]): PasteResult {
  let raw: unknown
  try {
    raw = JSON.parse(text.trim())
  } catch {
    return { ok: false, reason: 'That is not a copied Alt-ALM filter.' }
  }
  const r = raw as Record<string, unknown> | null
  if (typeof r !== 'object' || r === null || r.altAlmView !== 1) {
    return { ok: false, reason: 'That is not a copied Alt-ALM filter.' }
  }
  if (r.module !== collection) {
    return { ok: false, reason: `These settings are for ${String(r.module)}, not ${collection}.` }
  }
  const view = sanitize(r)
  if (!view) return { ok: false, reason: 'That is not a copied Alt-ALM filter.' }
  const known = new Set(fields)
  const dropped = Object.keys(view.filters).filter((f) => !known.has(f))
  const filters = Object.fromEntries(Object.entries(view.filters).filter(([f]) => known.has(f)))
  const sortKnown = known.has(view.sort)
  return {
    ok: true,
    view: { filters, sort: sortKnown ? view.sort : DEFAULT_SORT, desc: sortKnown ? view.desc : false },
    dropped,
  }
}
