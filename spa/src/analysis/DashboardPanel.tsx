import { useEffect, useMemo, useState } from 'react'
import type { AnalysisFolder, DashboardCell, DashboardPage, DashboardPageDetail, DashboardTree } from '../api/client.ts'
import { ApiError, fetchDashboardPage, fetchDashboardTree } from '../api/client.ts'
import { memoToPlainText } from '../detail/richText.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import { GraphView } from './GraphView.tsx'
import { SYSTEM, index, kindOf, systemRoots, userRoots } from './folderTree.ts'
import './AnalysisPanel.css'

interface Props {
  /** `DOMAIN/PROJECT`. */
  project: string
}

/**
 * ALM's Dashboard View (#125), read over REST (probe 65): the folder tree of dashboard pages, and a page as the grid
 * of analysis items ALM lays out. Each cell is drawn exactly as the Analysis View draws that item - or says why it
 * is not. Read-only.
 */
export function DashboardPanel({ project }: Props) {
  const [tree, setTree] = useState<DashboardTree | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [open, setOpen] = useState<Set<string>>(new Set())
  const [selected, setSelected] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchDashboardTree(project).then(
      (t) => {
        if (cancelled) return
        setTree(t)
        setOpen(new Set(userRoots(t.folders).map((f) => f.id)))
        // One page and nothing to choose between: open it.
        if (t.pages.length === 1) setSelected(t.pages[0].id)
      },
      (err) => {
        if (!cancelled) setError(err instanceof ApiError ? err.message : 'The Dashboard View could not be read.')
      },
    )
    return () => {
      cancelled = true
    }
  }, [project])

  const children = useMemo(() => index(tree?.folders ?? [], tree?.pages ?? []), [tree])

  if (error) {
    return (
      <div className="analysis-panel">
        <EmptyState title="The Dashboard View could not be read">{error}</EmptyState>
      </div>
    )
  }
  if (!tree) {
    return (
      <div className="analysis-panel">
        <p className="analysis-muted" role="status">
          Loading the Dashboard View…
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

  const pageLabel = (p: DashboardPage) => p.name ?? p.title ?? `Page ${p.id}`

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
            {kids.leaves.map((p) => (
              <li key={`p${p.id}`} role="treeitem" aria-level={level + 1} aria-selected={selected === p.id}>
                <button
                  type="button"
                  className={`analysis-node analysis-item${selected === p.id ? ' is-selected' : ''}`}
                  onClick={() => setSelected(p.id)}
                >
                  {pageLabel(p)}
                </button>
              </li>
            ))}
          </ul>
        )}
      </li>
    )
  }

  // ALM's own roots hold its module menus, never pages a user made; shown only when one does hold a page.
  const system = systemRoots(tree.folders).filter((f) => (children.get(f.id)?.leaves.length ?? 0) > 0)

  return (
    <div className="analysis-panel">
      <header className="analysis-header">
        <h2>
          Dashboard View{' '}
          <InfoTip label="Dashboard View">
            ALM’s dashboard pages, each a grid of graphs from the Analysis View. Read from ALM as they are; nothing
            here changes them. {tree.pages.length} {tree.pages.length === 1 ? 'page' : 'pages'}.
          </InfoTip>
        </h2>
      </header>
      <div className="analysis-body dashboard-body">
        <nav className="analysis-tree" aria-label="Dashboard pages">
          {tree.pages.length === 0 ? (
            <p className="analysis-muted">This project has no dashboard pages.</p>
          ) : (
            <ul role="tree">
              {userRoots(tree.folders).map((f) => renderFolder(f, 1))}
              {system.length > 0 && (
                <li role="treeitem" aria-expanded={open.has(SYSTEM)} aria-level={1}>
                  <button type="button" className="analysis-node analysis-folder" onClick={() => toggle(SYSTEM)}>
                    <span aria-hidden="true">{open.has(SYSTEM) ? '▾' : '▸'}</span> Built-in folders
                    <span className="analysis-muted"> {system.length}</span>
                  </button>
                  {open.has(SYSTEM) && <ul role="group">{system.map((f) => renderFolder(f, 2))}</ul>}
                </li>
              )}
            </ul>
          )}
        </nav>
        <section className="analysis-detail" aria-label="Selected page">
          {selected ? (
            <PageView key={selected} project={project} id={selected} />
          ) : (
            <p className="analysis-muted">Choose a page to see its graphs.</p>
          )}
        </section>
      </div>
    </div>
  )
}

function PageView({ project, id }: { project: string; id: string }) {
  const [detail, setDetail] = useState<DashboardPageDetail | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchDashboardPage(project, id).then(
      (d) => {
        if (!cancelled) setDetail(d)
      },
      (err) => {
        if (!cancelled) setError(err instanceof ApiError ? err.message : 'This page could not be read.')
      },
    )
    return () => {
      cancelled = true
    }
  }, [project, id])

  if (error) return <p className="analysis-muted" role="alert">{error}</p>
  if (!detail) return <p className="analysis-muted" role="status">Loading…</p>

  const { page, cells } = detail
  const description = detail.description ? memoToPlainText(detail.description).trim() : ''
  const columns = Math.max(1, ...cells.map((c) => c.column + c.width))
  return (
    <div className="analysis-item-detail">
      <h3>{page.title ?? page.name ?? `Page ${page.id}`}</h3>
      {description && <p className="analysis-description">{description}</p>}
      {cells.length === 0 ? (
        <p className="analysis-muted">This page has no graphs on it.</p>
      ) : (
        <div className="dashboard-grid" style={{ '--grid-columns': columns } as React.CSSProperties}>
          {cells.map((c) => (
            <Cell key={c.id} project={project} cell={c} />
          ))}
        </div>
      )}
    </div>
  )
}

function Cell({ project, cell }: { project: string; cell: DashboardCell }) {
  return (
    <article
      className="dashboard-cell"
      style={
        {
          '--cell-column': `${cell.column + 1} / span ${cell.width}`,
          '--cell-row': `${cell.row + 1} / span ${cell.height}`,
        } as React.CSSProperties
      }
      aria-label={cell.name ?? 'Unreadable graph'}
    >
      {cell.name === null || cell.analysisItemId === null ? (
        <p className="analysis-muted">
          This cell shows an analysis item Alt-ALM could not read — deleted, or private to someone else.
        </p>
      ) : (
        <>
          <h4 className="dashboard-cell-title">
            {cell.name} <span className="analysis-muted">{kindOf(cell)}</span>
          </h4>
          <GraphView project={project} id={cell.analysisItemId} />
        </>
      )}
    </article>
  )
}
