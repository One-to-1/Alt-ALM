import { useEffect, useState } from 'react'
import type { GridColumn, GroupBucket } from '../api/client.ts'
import { ApiError, fetchGroups } from '../api/client.ts'
import './GroupBar.css'
import { InfoTip } from '../shell/InfoTip.tsx'

/** ALM's own Group tab nests three deep; the BFF refuses more (probe 47 verified three). */
export const MAX_GROUP_LEVELS = 3

interface Props {
  project: string
  collection: string
  columns: GridColumn[]
  /** The fields grouped on, outermost first; empty for no grouping. */
  fields: string[]
  onFields: (fields: string[]) => void
  /**
   * The groups drilled into, one `drill` value per level from the outside in — a prefix of `fields`.
   * Empty for "all groups".
   */
  values: string[]
  onValues: (values: string[]) => void
}

type Status = 'idle' | 'loading' | 'ready' | 'error'

/** Biggest first at every level: the useful question is almost always "what is most of this?" */
function sortTree(buckets: GroupBucket[]): GroupBucket[] {
  return [...buckets]
    .sort((a, b) => b.size - a.size)
    .map((b) => ({ ...b, children: sortTree(b.children ?? []) }))
}

/**
 * ALM's Group By, as counted bucket rows — up to three levels (#157).
 *
 * <h2>Why counts here are trustworthy when the grid's are not</h2>
 *
 * Everywhere else this app refuses to print a total, because ALM's `TotalResults` describes the page
 * rather than the collection (probe 15 measured it reporting 0 for a populated collection). The
 * group endpoint is the exception: `groups/{fields}` returns a real `size` per bucket, server-side,
 * at every level of the nest (probe 47 matched all three levels against a full read).
 *
 * <h2>Drill-in re-queries, it does not filter the loaded page</h2>
 *
 * Clicking a bucket adds a filter and re-reads. Filtering the rows already on screen would have been
 * cheaper and wrong: the grid holds one page, so a 117-row bucket would show only the part of itself
 * that happened to be loaded, with a count beside it saying 117.
 *
 * <h2>One request for the whole nest</h2>
 *
 * ALM answers `groups/a,b,c` with the full tree, so choosing a second-level group re-renders from data
 * already here instead of asking again. Each level's row shows the children of the group chosen above it.
 */
export function GroupBar({ project, collection, columns, fields, onFields, values, onValues }: Props) {
  const [buckets, setBuckets] = useState<GroupBucket[]>([])
  const [status, setStatus] = useState<Status>('idle')
  const [error, setError] = useState<string | null>(null)

  // ALM's own Groupable flag decides what is offered — not the field type. A project can turn
  // grouping off for a field, and offering it anyway would produce a control that errors on use.
  const groupable = columns.filter((c) => c.groupable)
  const spec = fields.join(',')

  useEffect(() => {
    if (spec === '') {
      setBuckets([])
      setStatus('idle')
      return
    }
    let cancelled = false
    setStatus('loading')
    setError(null)
    fetchGroups(project, collection, spec.split(','))
      .then((result) => {
        if (cancelled) return
        setBuckets(sortTree(result))
        setStatus('ready')
      })
      .catch((err: unknown) => {
        if (cancelled) return
        setError(err instanceof ApiError ? err.message : 'Could not group by these fields.')
        setStatus('error')
      })
    return () => {
      cancelled = true
    }
  }, [project, collection, spec])

  if (groupable.length === 0) return null

  const labelOf = (name: string) => groupable.find((c) => c.name === name)?.label || name

  /** Changing level i keeps the levels above it and drops everything below — their groups no longer exist. */
  function setField(i: number, name: string) {
    const next = fields.slice(0, i)
    if (name !== '') next.push(name)
    onFields(next)
    onValues(values.slice(0, Math.min(i, values.length)))
  }

  // The rows to show: level 0 always; level i+1 once a group is chosen at level i and a field exists for it.
  const rows: { level: number; buckets: GroupBucket[] }[] = []
  if (status === 'ready') {
    let current = buckets
    for (let level = 0; level < fields.length; level++) {
      rows.push({ level, buckets: current })
      const chosen = current.find((b) => b.drill === values[level])
      if (!chosen) break
      current = chosen.children ?? []
    }
  }

  return (
    <div className="groupbar">
      <div className="groupbar-fields">
        {Array.from({ length: Math.min(fields.length + 1, MAX_GROUP_LEVELS) }, (_, i) => (
          <label key={i} className="groupbar-field">
            <span className="groupbar-label">{i === 0 ? 'Group by' : 'then by'}</span>
            <select className="field" value={fields[i] ?? ''} onChange={(e) => setField(i, e.target.value)}>
              <option value="">{i === 0 ? 'None' : '—'}</option>
              {groupable
                // a field already used at an outer level cannot be grouped on again
                .filter((c) => c.name === fields[i] || !fields.slice(0, i).includes(c.name))
                .map((c) => (
                  <option key={c.name} value={c.name}>
                    {c.label || c.name}
                  </option>
                ))}
            </select>
          </label>
        ))}
        <InfoTip label="grouping">
          Splits the records into groups by a field, and optionally by a second and third field inside each group.
          ALM counts every group on the server, so the counts cover every record, not just this page. Click a group
          to show only its records; then pick from the next row to narrow further.
        </InfoTip>
        {status === 'loading' && <span className="groupbar-note">Counting…</span>}
        {status === 'error' && (
          <span className="groupbar-note groupbar-error" role="alert">
            {error}
          </span>
        )}
        {status === 'ready' && buckets.length === 0 && (
          <span className="groupbar-note">No values to group by on this field.</span>
        )}
      </div>

      {rows.map(({ level, buckets: row }) => {
        const total = row.reduce((sum, b) => sum + b.size, 0)
        const active = values[level] ?? null
        return (
          <div key={level} className="groupbar-chips" role="group" aria-label={`Groups by ${labelOf(fields[level])}`}>
            {fields.length > 1 && <span className="groupbar-level">{labelOf(fields[level])}</span>}
            <button
              type="button"
              className={`groupbar-chip${active === null ? ' is-active' : ''}`}
              aria-pressed={active === null}
              onClick={() => onValues(values.slice(0, level))}
            >
              All
              {/* A real count, unlike anything else in this app — see the component comment. */}
              <span className="groupbar-count">{total}</span>
            </button>
            {row.map((b) => (
              <button
                key={b.drill}
                type="button"
                className={`groupbar-chip${active === b.drill ? ' is-active' : ''}`}
                aria-pressed={active === b.drill}
                onClick={() =>
                  onValues(active === b.drill ? values.slice(0, level) : [...values.slice(0, level), b.drill])
                }
                title={`${b.label} — ${b.size} ${b.size === 1 ? 'record' : 'records'}`}
              >
                {b.label || '(empty)'}
                <span className="groupbar-count">{b.size}</span>
              </button>
            ))}
          </div>
        )
      })}
    </div>
  )
}
