import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import type { GridColumn, TreeRow } from '../api/client.ts'
import { ApiError, fetchTreeRoots, fetchTreeRows } from '../api/client.ts'
import { unattachedRow } from './unattached.ts'
import { renderCell } from '../grid/renderers.tsx'
import { useRowKeys } from '../grid/rowKeys.ts'
import { Beaker, ChevronDown, ChevronRight, Doc, FolderIcon, Stack } from '../shell/icons.tsx'
import './TreeGrid.css'
import { capitalised, recordNoun } from '../shell/nouns.ts'
import { ColumnResizer, SizedColumns } from '../grid/ColumnResizer.tsx'
import { useColumnWidths } from '../grid/columnWidths.ts'

interface Props {
  project: string
  /** Tree collection, e.g. "requirements". */
  collection: string
  selectedId: string | null
  /**
   * The selection's collection when it is a LEAF (a test set in Test Lab's tree), null when it is one of the tree's
   * own nodes. Needed because ids are per collection: folder 18 and test set 18 are different rows.
   */
  selectedCollection?: string | null
  /** `via: 'keys'` when the arrow keys moved the selection (browsing - no folder opens, no Back step). */
  onSelect: (row: TreeRow, via?: 'keys') => void
  /** Scope the flat grid to this node. Double-click, never a plain click. */
  onOpenInGrid?: (row: TreeRow) => void
  /**
   * Fired from an effect once this project's columns are known.
   *
   * It is a prop rather than something the parent derives inside `renderToolbar`, because doing it
   * there means updating the parent's state *during this component's render* — React 19 warns, and
   * the update is not guaranteed to be applied.
   */
  onColumnsLoaded?: (columns: GridColumn[]) => void
  /** Column names to render beside the tree column, in metadata order. */
  visibleColumns?: string[]
  renderToolbar?: (columns: GridColumn[]) => React.ReactNode
  /**
   * Ancestors to open so a linked record becomes visible, root first.
   *
   * Set when following a link from another record's related-records tab. Expanding is not enough on
   * its own — the node also has to be scrolled to, since a deep hierarchy can put it well below the
   * fold, and a selection you cannot see reads as nothing having happened.
   */
  revealIds?: string[]
  /**
   * Bumped by the host to force a re-read of the whole tree — after a delete.
   *
   * ⚠️ It has to discard the cached children, not just re-fetch the root. The deleted node lives in
   * some parent's cached child list, and a tree that kept it would keep drawing a row that is gone
   * and would open a detail pane on a 404. The expansion state goes with it: which nodes were open
   * is a claim about a hierarchy that has just changed shape.
   */
  reloadToken?: number
}

/** Children keyed by parent id; absent = not fetched, empty = fetched and childless. */
type ChildMap = Record<string, TreeRow[]>

/** A row's identity: its id, qualified by its collection when it is a leaf from another collection. */
const rowKey = (row: TreeRow) => (row.collection ? `${row.collection}:${row.id}` : row.id)

/** One rendered line: a node plus how deep it sits. */
interface Line {
  row: TreeRow
  depth: number
}

/**
 * ALM's Requirements module rendered faithfully: ONE table whose first column indents and expands,
 * with the ordinary metadata-driven columns beside it.
 *
 * This is not a tree next to a grid. Treating those as alternatives was the wrong model — in ALM
 * you read a requirement's ID, cover status and owner *while* looking at where it sits in the
 * hierarchy, and a view that shows one or the other makes that impossible.
 */
export function TreeGrid({
  project,
  collection,
  selectedId,
  selectedCollection = null,
  onSelect,
  onOpenInGrid,
  onColumnsLoaded,
  visibleColumns,
  renderToolbar,
  revealIds,
  reloadToken = 0,
}: Props) {
  const [root, setRoot] = useState<TreeRow | null>(null)
  const [rootName, setRootName] = useState<string>('')
  const [columns, setColumns] = useState<GridColumn[]>([])
  const [children, setChildren] = useState<ChildMap>({})
  const [expanded, setExpanded] = useState<Set<string>>(new Set())
  const [loadingIds, setLoadingIds] = useState<Set<string>>(new Set())
  const [status, setStatus] = useState<'loading' | 'ready' | 'error'>('loading')
  const [error, setError] = useState<string | null>(null)

  // Parents already fetched or in flight. A ref so the look-ahead prefetch does not re-trigger
  // itself when it lands — that would be an endless fetch loop, one level spawning the next.
  const fetchedRef = useRef<Set<string>>(new Set())

  /**
   * Which tree the in-flight reads belong to. Bumped whenever the project or module changes.
   *
   * ⚠️ Without this, switching project from the dropdown left the tree permanently empty, and the
   * `cancelled` flag the other effects use could not have fixed it — the damage was not a stale
   * `setState`, it was a stale write to {@link fetchedRef}. The old project's prefetch resolves
   * *after* the reset, marks the new project's ids as already-fetched, and every real request for
   * them is then skipped as redundant. The tree renders its root and nothing under it, forever.
   *
   * Latent until 2026-08-17: the screenshot harness always switched project before the first level
   * had loaded, so the race never had anything in flight to lose.
   */
  const epochRef = useRef(0)

  useEffect(() => {
    let cancelled = false
    epochRef.current += 1
    setStatus('loading')
    setRoot(null)
    setColumns([])
    setChildren({})
    setExpanded(new Set())
    // Spinners belong to requests the epoch bump has just orphaned; their `finally` will not run.
    setLoadingIds(new Set())
    setError(null)
    fetchedRef.current = new Set()

    fetchTreeRoots(project)
      .then((roots) => {
        if (cancelled) return
        const mine = roots.find((r) => r.collection === collection)
        if (!mine?.root) {
          setError(mine?.error ?? `${capitalised(recordNoun(collection, true))} are not a tree in this project.`)
          setStatus('error')
          return
        }
        setRootName(mine.root.name)
        setRoot({
          id: mine.root.id,
          parentId: '',
          hasChildren: true,
          values: { id: [mine.root.id], name: [mine.root.name] },
          error: null,
        })
        setStatus('ready')
      })
      .catch((err: unknown) => {
        if (cancelled) return
        setError(err instanceof ApiError ? err.message : 'Could not load the tree.')
        setStatus('error')
      })

    return () => {
      cancelled = true
    }
  }, [project, collection, reloadToken])

  const loadLevel = useCallback(
    (parentIds: string[], visible: boolean) => {
      const epoch = epochRef.current
      const wanted = parentIds.filter((id) => !fetchedRef.current.has(id))
      if (wanted.length === 0) return
      for (const id of wanted) fetchedRef.current.add(id)

      if (visible) {
        setLoadingIds((prev) => {
          const next = new Set(prev)
          for (const id of wanted) next.add(id)
          return next
        })
      }

      fetchTreeRows(project, collection, wanted)
        .then((result) => {
          // Superseded: these rows belong to a project nobody is looking at. Returning here is not
          // just tidiness — the recursive prefetch below would otherwise poison the NEW tree's
          // fetched-set with ids it never actually loaded.
          if (epochRef.current !== epoch) return
          setColumns((prev) => (prev.length > 0 ? prev : result.columns))
          // Seed every requested parent with [] so "fetched and childless" is distinguishable
          // from "never fetched" — otherwise an empty folder retries forever.
          const grouped: ChildMap = {}
          for (const id of wanted) grouped[id] = []
          for (const node of result.nodes) {
            ;(grouped[node.parentId] ??= []).push(node)
          }
          setChildren((prev) => ({ ...prev, ...grouped }))

          // Look ahead one level so expanding is instant.
          const next = result.nodes.filter((n) => n.hasChildren).map((n) => n.id)
          if (next.length > 0) loadLevel(next, false)
        })
        .catch(() => {
          if (epochRef.current !== epoch) return
          // Clearing the marks lets a later expand retry rather than failing permanently.
          for (const id of wanted) fetchedRef.current.delete(id)
          setChildren((prev) => {
            const next = { ...prev }
            for (const id of wanted) next[id] ??= []
            return next
          })
        })
        .finally(() => {
          if (!visible || epochRef.current !== epoch) return
          setLoadingIds((prev) => {
            const next = new Set(prev)
            for (const id of wanted) next.delete(id)
            return next
          })
        })
    },
    [project, collection],
  )

  // Open the root once, so the table is never a single collapsed line.
  useEffect(() => {
    if (root && !fetchedRef.current.has(root.id)) {
      setExpanded(new Set([root.id]))
      loadLevel([root.id], true)
    }
  }, [root, loadLevel])

  useEffect(() => {
    if (columns.length > 0) onColumnsLoaded?.(columns)
  }, [columns, onColumnsLoaded])

  // Open the ancestors of a linked record. Each level still has to be fetched — the ids alone do
  // not put rows on screen — so this both expands and loads.
  useEffect(() => {
    if (!revealIds || revealIds.length === 0) return
    setExpanded((prev) => {
      const next = new Set(prev)
      for (const id of revealIds) next.add(id)
      return next
    })
    loadLevel(revealIds, true)
  }, [revealIds, loadLevel])

  // Scroll the selected row into view once it exists. Deliberately keyed on the row element rather
  // than on selectedId: the row appears only after its level has loaded, which is several renders
  // after the id was set, and scrolling before then silently does nothing.
  const selectedRef = useRef<HTMLTableRowElement | null>(null)
  useEffect(() => {
    selectedRef.current?.scrollIntoView({ block: 'center', behavior: 'smooth' })
  }, [selectedId, children])

  const setOpen = useCallback(
    (row: TreeRow, open: boolean) => {
      setExpanded((prev) => {
        const next = new Set(prev)
        if (open) next.add(row.id)
        else next.delete(row.id)
        return next
      })
      if (open) loadLevel([row.id], true)
    },
    [loadLevel],
  )

  /** Selecting opens, and never closes: a row you are reading must not vanish under the click. */
  const handleSelect = useCallback(
    (row: TreeRow) => {
      onSelect(row)
      if (row.hasChildren && !expanded.has(row.id)) setOpen(row, true)
    },
    [onSelect, expanded, setOpen],
  )

  /** Flatten the open parts of the hierarchy into the row list the table renders. */
  const lines = useMemo(() => {
    if (!root) return []
    const out: Line[] = [{ row: root, depth: 0 }]
    const walk = (parentId: string, depth: number) => {
      if (!expanded.has(parentId)) return
      for (const child of children[parentId] ?? []) {
        out.push({ row: child, depth })
        // A leaf has no children - and its id may equal an open folder's, whose children must not appear under it.
        if (!child.collection) walk(child.id, depth + 1)
      }
    }
    walk(root.id, 1)
    // ALM's "Unattached" (probe 73): drawn once the root's own level has loaded, after its folders.
    const unattached = expanded.has(root.id) && children[root.id] ? unattachedRow(collection, root.id) : null
    if (unattached) {
      out.push({ row: unattached, depth: 1 })
      walk(unattached.id, 2)
    }
    return out
  }, [root, children, expanded, collection])

  const folderTree = collection.endsWith('-folders')

  const shownColumns = useMemo(() => {
    // The name column IS the tree column, so it never repeats as an ordinary column.
    const rest = columns.filter((c) => c.name !== 'name')
    if (!visibleColumns || visibleColumns.length === 0) return rest
    // Follow the CHOSEN order, not metadata order — ALM reads Req ID, Direct Cover Status,
    // Initiator, Modified in that sequence, and metadata order scrambles it.
    const byName = new Map(rest.map((c) => [c.name, c]))
    return visibleColumns
      .map((n) => byName.get(n))
      .filter((c): c is GridColumn => c !== undefined)
  }, [columns, visibleColumns])

  // Arrow browsing selects without opening folders: walking past twenty folders must not expand all twenty.
  const sizing = useColumnWidths(`${project}.${collection}.tree`)
  const sizedNames = ['name', ...shownColumns.map((c) => c.name)]

  const rowKeys = useRowKeys((index) => {
    const line = lines[index]
    if (line) onSelect(line.row, 'keys')
  })
  const selectedIndex = lines.findIndex(
    ({ row }) => selectedId === row.id && (row.collection ?? null) === selectedCollection,
  )
  // The one row in the Tab order (a roving tab stop - rowKeys.ts).
  const tabStopIndex = selectedIndex >= 0 ? selectedIndex : 0

  if (status === 'loading') {
    return (
      <div className="treegrid">
        <div className="treegrid-skeleton" role="status" aria-label="Loading tree">
          {Array.from({ length: 12 }, (_, i) => (
            <div key={i} className="treegrid-skeleton-row" />
          ))}
        </div>
      </div>
    )
  }

  if (status === 'error' || !root) {
    return (
      <div className="treegrid">
        <div className="treegrid-state" role="alert">
          <p className="treegrid-state-title">Tree unavailable</p>
          <p>{error}</p>
        </div>
      </div>
    )
  }

  return (
    <div className="treegrid">
      {renderToolbar && <div className="grid-toolbar">{renderToolbar(columns)}</div>}

      <div className="treegrid-scroll">
        <table ref={sizing.tableRef} {...sizing.tableProps(sizedNames)}>
          <SizedColumns sizing={sizing} names={sizedNames} />
          <caption className="sr-only">
            {collection} hierarchy under {rootName}
          </caption>
          <thead>
            <tr>
              <th scope="col" className="treegrid-namecol" data-col="name">
                Name
                <ColumnResizer sizing={sizing} name="name" label="Name" />
              </th>
              {shownColumns.map((c) => (
                <th scope="col" key={c.name} data-col={c.name}>
                  {c.label || c.name}
                  <ColumnResizer sizing={sizing} name={c.name} label={c.label || c.name} />
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {lines.map(({ row, depth }, index) => {
              const leaf = Boolean(row.collection)
              const isOpen = !leaf && expanded.has(row.id)
              const isSelected = selectedId === row.id && (row.collection ?? null) === selectedCollection
              const isLoading = !leaf && loadingIds.has(row.id)
              const name = row.values['name']?.[0] ?? `#${row.id}`
              // In a folder tree every node is a folder, childless or not; only leaves and requirement-like nodes
              // without children are documents.
              const folder = !leaf && (row.hasChildren || folderTree)

              return (
                <tr
                  key={rowKey(row)}
                  ref={isSelected ? selectedRef : undefined}
                  className={
                    [row.error ? 'row-degraded' : '', isSelected ? 'row-selected' : '']
                      .filter(Boolean)
                      .join(' ') || undefined
                  }
                  aria-selected={isSelected}
                  data-nav-index={index}
                  tabIndex={index === tabStopIndex ? 0 : -1}
                  onClick={() => handleSelect(row)}
                  // Open-in-grid scopes the grid to a FOLDER; a leaf is a record, not a scope.
                  onDoubleClick={() => (leaf ? undefined : onOpenInGrid?.(row))}
                  onKeyDown={(e) => {
                    if (rowKeys(e)) return
                    if (e.key === 'Enter' || e.key === ' ') {
                      e.preventDefault()
                      handleSelect(row)
                    } else if (e.key === 'ArrowRight' && row.hasChildren && !isOpen) {
                      setOpen(row, true)
                    } else if (e.key === 'ArrowLeft' && isOpen) {
                      setOpen(row, false)
                    }
                  }}
                >
                  {/* The flex row lives in a DIV inside the cell, not on the cell itself:
                      `display:flex` on a <td> drops it out of the table layout algorithm, so the
                      cell stops tracking its column's width and the row tint breaks mid-row. */}
                  <td className="treegrid-namecell">
                    <div className="treegrid-nameflex">
                      <span
                        className="treegrid-indent"
                        style={{ width: `${depth * 16}px` }}
                        aria-hidden="true"
                      />
                      {row.hasChildren ? (
                        <button
                          type="button"
                          className="treegrid-twisty"
                          aria-label={isOpen ? `Collapse ${name}` : `Expand ${name}`}
                          aria-expanded={isOpen}
                          onClick={(e) => {
                            e.stopPropagation()
                            setOpen(row, !isOpen)
                          }}
                        >
                          {isOpen ? <ChevronDown /> : <ChevronRight />}
                        </button>
                      ) : (
                        <span className="treegrid-twisty treegrid-twisty-leaf" aria-hidden="true" />
                      )}
                      <span
                        className={`treegrid-icon${folder ? ' is-folder' : ''}${leaf ? ' is-leaf' : ''}`}
                        aria-hidden="true"
                      >
                        {leaf ? row.collection === 'tests' ? <Beaker /> : <Stack /> : folder ? <FolderIcon open={isOpen} /> : <Doc />}
                      </span>
                      <span className="treegrid-name" title={leaf ? `${name} (#${row.id})` : name}>
                        {name}
                      </span>
                      {isLoading && <span className="treegrid-spinner" aria-hidden="true" />}
                    </div>
                  </td>

                  {shownColumns.map((c) => {
                    // The columns are the FOLDER's. A leaf shares most field names (modified, description...), but
                    // its id is not a folder id, so it does not go under that header.
                    const values = leaf && c.name === 'id' ? [] : (row.values[c.name] ?? [])
                    return (
                      <td key={c.name} title={values.join(', ')}>
                        {renderCell(c, values)}
                      </td>
                    )
                  })}
                </tr>
              )
            })}
          </tbody>
        </table>
      </div>

      <div className="treegrid-footer">
        <span>
          {lines.length - 1} {lines.length === 2 ? 'row' : 'rows'} shown
        </span>
      </div>
    </div>
  )
}
