import { useEffect, useMemo, useState } from 'react'
import type { AnalysisDetail, AnalysisFolder, AnalysisGraph, AnalysisItem, AnalysisTree } from '../api/client.ts'
import { ApiError, fetchAnalysisGraph, fetchAnalysisItem, fetchAnalysisTree } from '../api/client.ts'
import { memoToPlainText } from '../detail/richText.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import { SummaryChart } from './SummaryChart.tsx'
import './AnalysisPanel.css'

interface Props {
  /** `DOMAIN/PROJECT`. */
  project: string
}

/** ALM's names for an item's kind, as the stock Analysis View labels them. */
const KIND: Record<string, string> = {
  SummaryGraph: 'Summary graph',
  ProgressGraph: 'Progress graph',
  TrendGraph: 'Trend graph',
  AgeGraph: 'Age graph',
  TemplateBasedReport: 'Project report',
}

function kindOf(item: AnalysisItem): string {
  return (item.subType && KIND[item.subType]) || item.subType || item.type || 'Item'
}

/**
 * ALM's Analysis View (#124), read over REST (probe 61): the folder tree of graphs and reports, and what each one
 * is. Read-only - nothing here creates, edits or runs an item.
 */
export function AnalysisPanel({ project }: Props) {
  const [tree, setTree] = useState<AnalysisTree | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [open, setOpen] = useState<Set<string>>(new Set())
  const [selected, setSelected] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchAnalysisTree(project).then(
      (t) => {
        if (cancelled) return
        setTree(t)
        // Open Public and Private, as the stock tree does; ALM's own folders stay folded away.
        setOpen(new Set(userRoots(t).map((f) => f.id)))
      },
      (err) => {
        if (!cancelled) setError(err instanceof ApiError ? err.message : 'The Analysis View could not be read.')
      },
    )
    return () => {
      cancelled = true
    }
  }, [project])

  const children = useMemo(() => index(tree), [tree])

  if (error) {
    return (
      <div className="analysis-panel">
        <EmptyState title="The Analysis View could not be read">{error}</EmptyState>
      </div>
    )
  }
  if (!tree) {
    return (
      <div className="analysis-panel">
        <p className="analysis-muted" role="status">
          Loading the Analysis View…
        </p>
      </div>
    )
  }

  const toggle = (id: string) =>
    setOpen((prev) => {
      const next = new Set(prev)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })

  const renderFolder = (folder: AnalysisFolder, level: number) => {
    const isOpen = open.has(folder.id)
    const kids = children.get(folder.id) ?? { folders: [], items: [] }
    return (
      <li key={`f${folder.id}`} role="treeitem" aria-expanded={isOpen} aria-level={level}>
        <button type="button" className="analysis-node analysis-folder" onClick={() => toggle(folder.id)}>
          <span aria-hidden="true">{isOpen ? '▾' : '▸'}</span> {folder.name ?? `Folder ${folder.id}`}
          <span className="analysis-muted"> {kids.folders.length + kids.items.length}</span>
        </button>
        {isOpen && (kids.folders.length > 0 || kids.items.length > 0) && (
          <ul role="group">
            {kids.folders.map((f) => renderFolder(f, level + 1))}
            {kids.items.map((i) => (
              <li key={`i${i.id}`} role="treeitem" aria-level={level + 1} aria-selected={selected === i.id}>
                <button
                  type="button"
                  className={`analysis-node analysis-item${selected === i.id ? ' is-selected' : ''}`}
                  onClick={() => setSelected(i.id)}
                >
                  {i.name ?? `Item ${i.id}`} <span className="analysis-muted">{kindOf(i)}</span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </li>
    )
  }

  return (
    <div className="analysis-panel">
      <header className="analysis-header">
        <h2>
          Analysis View{' '}
          <InfoTip label="Analysis View">
            ALM’s graphs and project reports, in its own folders. Read from ALM as they are; nothing here changes
            them. {tree.items.length} items in {tree.folders.length} folders.
          </InfoTip>
        </h2>
      </header>
      <div className="analysis-body">
        <nav className="analysis-tree" aria-label="Analysis items">
          {tree.folders.length === 0 && tree.items.length === 0 ? (
            <p className="analysis-muted">This project has no graphs or reports.</p>
          ) : (
            <ul role="tree">
              {userRoots(tree).map((f) => renderFolder(f, 1))}
              {systemRoots(tree).length > 0 && (
                <li role="treeitem" aria-expanded={open.has(SYSTEM)} aria-level={1}>
                  <button type="button" className="analysis-node analysis-folder" onClick={() => toggle(SYSTEM)}>
                    <span aria-hidden="true">{open.has(SYSTEM) ? '▾' : '▸'}</span> Built-in menus and
                    reports
                    <span className="analysis-muted"> {systemRoots(tree).length}</span>
                  </button>
                  {open.has(SYSTEM) && <ul role="group">{systemRoots(tree).map((f) => renderFolder(f, 2))}</ul>}
                </li>
              )}
            </ul>
          )}
        </nav>
        <section className="analysis-detail" aria-label="Selected item">
          {selected ? (
            <ItemDetail key={selected} project={project} id={selected} />
          ) : (
            <p className="analysis-muted">Choose a graph or report to see what it is.</p>
          )}
        </section>
      </div>
    </div>
  )
}

function ItemDetail({ project, id }: { project: string; id: string }) {
  const [detail, setDetail] = useState<AnalysisDetail | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchAnalysisItem(project, id).then(
      (d) => {
        if (!cancelled) setDetail(d)
      },
      (err) => {
        if (!cancelled) setError(err instanceof ApiError ? err.message : 'This item could not be read.')
      },
    )
    return () => {
      cancelled = true
    }
  }, [project, id])

  if (error) return <p className="analysis-muted" role="alert">{error}</p>
  if (!detail) return <p className="analysis-muted" role="status">Loading…</p>

  const { item, graph } = detail
  const description = detail.description ? memoToPlainText(detail.description).trim() : ''
  return (
    <div className="analysis-item-detail">
      <h3>{item.name ?? `Item ${item.id}`}</h3>
      <dl className="analysis-facts">
        <dt>Kind</dt>
        <dd>{kindOf(item)}</dd>
        <dt>About</dt>
        <dd>{item.module && item.module !== 'UnspecifiedEntity' ? item.module : '—'}</dd>
        <dt>Owner</dt>
        <dd>{item.owner ?? '—'}</dd>
        <dt>Shared</dt>
        <dd>{item.isPublic ? 'Public' : 'Private'}</dd>
        <dt>Last modified</dt>
        <dd>{item.lastModified ?? '—'}</dd>
        {graph && (
          <>
            <dt>X axis</dt>
            <dd>
              <code>{graph.xAxisField ?? '—'}</code>
            </dd>
            <dt>Grouped by</dt>
            <dd>{graph.groupByField ? <code>{graph.groupByField}</code> : '—'}</dd>
            {graph.filtered && (
              <>
                <dt>Filter</dt>
                <dd>Has a filter Alt-ALM does not read yet</dd>
              </>
            )}
          </>
        )}
      </dl>
      {description && <p className="analysis-description">{description}</p>}
      {graph && <GraphView project={project} id={item.id} />}
    </div>
  )
}

/** Draws the graph from ALM's own counts, or says plainly why it cannot be drawn faithfully. */
function GraphView({ project, id }: { project: string; id: string }) {
  const [graph, setGraph] = useState<AnalysisGraph | null>(null)
  const [reason, setReason] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchAnalysisGraph(project, id).then(
      (g) => {
        if (!cancelled) setGraph(g)
      },
      (err) => {
        if (cancelled) return
        setReason(
          err instanceof ApiError && err.status === 422 && err.detail
            ? err.detail
            : 'The counts for this graph could not be read.',
        )
      },
    )
    return () => {
      cancelled = true
    }
  }, [project, id])

  if (reason) return <p className="analysis-muted" role="status">{reason}</p>
  if (!graph) return <p className="analysis-muted" role="status">Counting…</p>
  return <SummaryChart graph={graph} />
}

/** The pseudo-folder ALM's own roots are gathered under. Not an id ALM uses (its ids are numbers). */
const SYSTEM = 'system'

/** The roots a user browses: ALM's Public and Private folders (probe 61). */
const USER_ROOTS = new Set(['hp.analysis.public', 'hp.analysis.private'])

/** Folders whose parent is not itself a folder - ALM roots them at -1, and the tree should not care which. */
function roots(tree: AnalysisTree): AnalysisFolder[] {
  const ids = new Set(tree.folders.map((f) => f.id))
  return tree.folders.filter((f) => !f.parentId || !ids.has(f.parentId))
}

/**
 * Public and Private, first. A root with no logical name is a user's own and also belongs here - only ALM's named
 * system roots (each module's Analysis menu, the built-in reports) go under "Built-in menus and reports".
 */
function userRoots(tree: AnalysisTree): AnalysisFolder[] {
  return roots(tree).filter((f) => !f.logicalName || USER_ROOTS.has(f.logicalName))
}

function systemRoots(tree: AnalysisTree): AnalysisFolder[] {
  return roots(tree).filter((f) => f.logicalName !== null && !USER_ROOTS.has(f.logicalName))
}

function index(tree: AnalysisTree | null): Map<string, { folders: AnalysisFolder[]; items: AnalysisItem[] }> {
  const map = new Map<string, { folders: AnalysisFolder[]; items: AnalysisItem[] }>()
  if (!tree) return map
  const slot = (id: string) => {
    let s = map.get(id)
    if (!s) map.set(id, (s = { folders: [], items: [] }))
    return s
  }
  for (const f of tree.folders) if (f.parentId) slot(f.parentId).folders.push(f)
  for (const i of tree.items) if (i.parentId) slot(i.parentId).items.push(i)
  const byName = (a: { name: string | null }, b: { name: string | null }) => (a.name ?? '').localeCompare(b.name ?? '')
  for (const s of map.values()) {
    s.folders.sort(byName)
    s.items.sort(byName)
  }
  return map
}
