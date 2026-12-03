import { useEffect, useState } from 'react'
import { fetchFavorites, type AlmFavorite, type GridColumn } from '../api/client.ts'
import { forbiddenCharIn, type GridView } from './viewState.ts'

interface Props {
  project: string | null
  collection: string
  columns: GridColumn[]
  onApply: (view: GridView, columns: string[] | null) => void
}

/**
 * ALM's own public favorites for this module (P6, #117/#160) - read-only. Choosing one REPLACES the grid's
 * filters, sort and columns with the favorite's, keeping only fields this project's grid has (a favorite can name a
 * field that was since removed, and the BFF refuses an unknown filter field). Rendered only when there are some.
 */
export function AlmFavorites({ project, collection, columns, onApply }: Props) {
  const [favorites, setFavorites] = useState<AlmFavorite[]>([])
  // What the last applied favorite named that this grid could not take - said, never silently dropped.
  const [skipped, setSkipped] = useState<string[]>([])

  useEffect(() => {
    let cancelled = false
    setFavorites([])
    setSkipped([])
    if (!project) return
    fetchFavorites(project, collection)
      .then((f) => !cancelled && setFavorites(f))
      // No favorites is the ordinary case, and a failed read must not take the grid down with it.
      .catch(() => !cancelled && setFavorites([]))
    return () => {
      cancelled = true
    }
  }, [project, collection])

  if (favorites.length === 0) return null

  function apply(id: string) {
    const f = favorites.find((x) => x.id === id)
    if (!f) return
    const names = new Set(columns.map((c) => c.name))
    const filters: Record<string, string> = {}
    const dropped = new Set<string>(f.unsentFilters ?? [])
    for (const [field, value] of Object.entries(f.filters)) {
      if (names.has(field) && !forbiddenCharIn(value)) filters[field] = value
      else dropped.add(field)
    }
    const shown = f.columns.filter((c) => names.has(c))
    for (const c of f.columns) if (!names.has(c)) dropped.add(c)
    if (f.sort && !names.has(f.sort)) dropped.add(f.sort)
    setSkipped([...dropped])
    onApply(
      { filters, sort: f.sort && names.has(f.sort) ? f.sort : 'id', desc: f.sort ? f.desc : false },
      shown.length > 0 ? shown : null,
    )
  }

  return (
    <>
    <select
      className="field grid-favorites"
      aria-label="Apply an ALM favorite"
      title="ALM's public favorites for this module: applies their filters, sort and columns"
      value=""
      onChange={(e) => apply(e.target.value)}
    >
      <option value="">ALM favorites ({favorites.length})</option>
      {favorites.map((f) => (
        <option key={f.id} value={f.id}>
          {f.name}
        </option>
      ))}
    </select>
    {skipped.length > 0 && (
      <span className="groupbar-note" role="status" title={skipped.join(', ')}>
        {skipped.length} {skipped.length === 1 ? 'field' : 'fields'} from the favorite skipped (not in this grid, or a
        filter this grid cannot send)
      </span>
    )}
    </>
  )
}
