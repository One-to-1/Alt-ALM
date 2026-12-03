import { useCallback, useEffect, useState } from 'react'
import { ApiError, fetchFavorites, saveFavorite, type AlmFavorite, type GridColumn } from '../api/client.ts'
import { forbiddenCharIn, type GridView } from './viewState.ts'

/** The grids whose ALM module number was read off live data (probe 57); the BFF refuses saving anywhere else. */
const SAVABLE = new Set(['requirements', 'defects'])

interface Props {
  project: string | null
  collection: string
  columns: GridColumn[]
  onApply: (view: GridView, columns: string[] | null) => void
  /** The grid's view as it stands - what "Save as ALM favorite" saves. */
  view?: GridView
  visibleColumns?: string[]
  /** Whether this project takes writes; saving is offered only when it does. */
  writable?: boolean
}

/**
 * ALM's own public favorites for this module (P6, #117/#160). Choosing one REPLACES the grid's filters, sort and
 * columns with the favorite's, keeping only fields this project's grid has (a favorite can name a field that was
 * since removed, and the BFF refuses an unknown filter field). "Save as ALM favorite" writes the grid's view as a
 * new PUBLIC favorite (probe 57) - public because every Alt-ALM user is ALM's one API user.
 */
export function AlmFavorites({ project, collection, columns, onApply, view, visibleColumns, writable }: Props) {
  const [favorites, setFavorites] = useState<AlmFavorite[]>([])
  // What the last applied favorite named that this grid could not take - said, never silently dropped.
  const [skipped, setSkipped] = useState<string[]>([])
  const [naming, setNaming] = useState(false)
  const [name, setName] = useState('')
  const [busy, setBusy] = useState(false)
  const [note, setNote] = useState<{ tone: 'ok' | 'error' | 'unknown'; text: string } | null>(null)
  const [reloads, setReloads] = useState(0)

  useEffect(() => {
    let cancelled = false
    setFavorites([])
    if (!project) return
    fetchFavorites(project, collection)
      .then((f) => !cancelled && setFavorites(f))
      // No favorites is the ordinary case, and a failed read must not take the grid down with it.
      .catch(() => !cancelled && setFavorites([]))
    return () => {
      cancelled = true
    }
  }, [project, collection, reloads])

  // A different grid starts clean: nothing skipped, no half-typed name, no note about another module.
  useEffect(() => {
    setSkipped([])
    setNaming(false)
    setNote(null)
  }, [project, collection])

  const reload = useCallback(() => setReloads((n) => n + 1), [])

  const canSave = !!project && !!view && !!writable && SAVABLE.has(collection)
  if (favorites.length === 0 && !canSave) return null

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

  async function save() {
    const trimmed = name.trim()
    if (!project || !view || !trimmed) return
    setBusy(true)
    setNote(null)
    try {
      const result = await saveFavorite(project, collection, {
        name: trimmed,
        filters: view.filters,
        sort: view.sort,
        desc: view.desc,
        columns: visibleColumns ?? [],
      })
      if (result.kind === 'committed' || (result.kind === 'unknown' && result.verified)) {
        setNote({ tone: 'ok', text: `Saved “${trimmed}” as a public ALM favorite` })
        setNaming(false)
        setName('')
      } else if (result.kind === 'unknown') {
        // A 5xx may have saved it: never offer to send it again, only to look at the list.
        setNote({ tone: 'unknown', text: result.detail })
        setNaming(false)
      } else {
        setNote({ tone: 'error', text: result.kind === 'rejected' ? result.detail : 'ALM refused the favorite' })
      }
      reload()
    } catch (e) {
      setNote({ tone: 'error', text: e instanceof ApiError ? (e.detail ?? e.message) : 'Saving the favorite failed' })
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      {favorites.length > 0 && (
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
      )}
      {canSave && !naming && (
        <button
          type="button"
          className="btn btn-ghost"
          title="Save this grid's filters, sort and columns as a new PUBLIC favorite in ALM, visible to everyone in this project"
          onClick={() => {
            setNaming(true)
            setNote(null)
          }}
        >
          Save as ALM favorite
        </button>
      )}
      {canSave && naming && (
        <form
          className="favorite-save"
          onSubmit={(e) => {
            e.preventDefault()
            void save()
          }}
        >
          <input
            className="field"
            aria-label="New ALM favorite name"
            placeholder="Favorite name"
            maxLength={255}
            value={name}
            autoFocus
            onChange={(e) => setName(e.target.value)}
            onKeyDown={(e) => e.key === 'Escape' && setNaming(false)}
          />
          <button type="submit" className="btn" disabled={busy || !name.trim()}>
            {busy ? 'Saving…' : 'Save'}
          </button>
          <button type="button" className="btn btn-ghost" disabled={busy} onClick={() => setNaming(false)}>
            Cancel
          </button>
        </form>
      )}
      {note && (
        <span className={`groupbar-note favorite-note-${note.tone}`} role="status">
          {note.text}
        </span>
      )}
      {skipped.length > 0 && (
        <span className="groupbar-note" role="status" title={skipped.join(', ')}>
          {skipped.length} {skipped.length === 1 ? 'field' : 'fields'} from the favorite skipped (not in this grid, or a
          filter this grid cannot send)
        </span>
      )}
    </>
  )
}
