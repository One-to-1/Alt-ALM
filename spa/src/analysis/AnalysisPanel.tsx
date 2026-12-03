import { useEffect, useMemo, useState } from 'react'
import type { AnalysisDetail, AnalysisFolder, AnalysisTree } from '../api/client.ts'
import { ApiError, fetchAnalysisItem, fetchAnalysisTree } from '../api/client.ts'
import { memoToPlainText } from '../detail/richText.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import { GraphView } from './GraphView.tsx'
import { SYSTEM, index, kindOf, systemRoots as systemFolders, userRoots as userFolders } from './folderTree.ts'
import './AnalysisPanel.css'

interface Props {
  /** `DOMAIN/PROJECT`. */
  project: string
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

  const children = useMemo(() => index(tree?.folders ?? [], tree?.items ?? []), [tree])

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
    const kids = children.get(folder.id) ?? { folders: [], leaves: [] }
    return (
      <li key={`f${folder.id}`} role="treeitem" aria-expanded={isOpen} aria-level={level}>
        <button type="button" className="analysis-node analysis-folder" onClick={() => toggle(folder.id)}>
          <span aria-hidden="true">{isOpen ? '▾' : '▸'}</span> {folder.name ?? `Folder ${folder.id}`}
          <span className="analysis-muted"> {kids.folders.length + kids.leaves.length}</span>
        </button>
        {isOpen && (kids.folders.length > 0 || kids.leaves.length > 0) && (
          <ul role="group">
            {kids.folders.map((f) => renderFolder(f, level + 1))}
            {kids.leaves.map((i) => (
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

/** Public and Private first; ALM's own roots fold under "Built-in menus and reports". */
function userRoots(tree: AnalysisTree): AnalysisFolder[] {
  return userFolders(tree.folders)
}

function systemRoots(tree: AnalysisTree): AnalysisFolder[] {
  return systemFolders(tree.folders)
}
