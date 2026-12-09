import { useEffect, useMemo, useState } from 'react'
import type { Library, LibraryFolder, LibrariesView } from '../api/client.ts'
import { ApiError, fetchLibraries } from '../api/client.ts'
import { TONE_CLASS } from '../detail/statusTone.ts'
import { partRoot, stateLabel } from './libraries.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import '../analysis/AnalysisPanel.css'
import './Libraries.css'

interface Props {
  /** `DOMAIN/PROJECT`. */
  project: string
}

function errorText(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.detail ?? err.message
  return fallback
}

/**
 * ALM's Libraries (P7d, probe 71), read-only: the library folders, each library's content (its parts) and its
 * baselines with their capture state. REST has none of it; the whole module comes through the Windows add-on, so a
 * server without one says so here instead of showing an empty module.
 */
export function LibrariesPanel({ project }: Props) {
  const [view, setView] = useState<LibrariesView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [selected, setSelected] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchLibraries(project).then(
      (v) => {
        if (cancelled) return
        setView(v)
        if (v.libraries.length === 1) setSelected(v.libraries[0].id)
      },
      (err) => {
        if (!cancelled) setError(errorText(err, 'The libraries could not be read.'))
      },
    )
    return () => {
      cancelled = true
    }
  }, [project])

  const kids = useMemo(() => {
    const folders = new Map<string, LibraryFolder[]>()
    const libraries = new Map<string, Library[]>()
    for (const f of view?.folders ?? []) if (f.parentId) folders.set(f.parentId, [...(folders.get(f.parentId) ?? []), f])
    for (const l of view?.libraries ?? [])
      if (l.folderId) libraries.set(l.folderId, [...(libraries.get(l.folderId) ?? []), l])
    return { folders, libraries }
  }, [view])

  if (error) {
    return (
      <div className="analysis-panel">
        <EmptyState title="Libraries could not be read">{error}</EmptyState>
      </div>
    )
  }
  if (!view) {
    return (
      <div className="analysis-panel">
        <p className="analysis-muted" role="status">
          Loading the libraries…
        </p>
      </div>
    )
  }

  const folderIds = new Set(view.folders.map((f) => f.id))
  const roots = view.folders.filter((f) => !f.parentId || !folderIds.has(f.parentId))
  // A library whose folder the add-on did not return still belongs on screen.
  const orphans = view.libraries.filter((l) => !l.folderId || !folderIds.has(l.folderId))
  const byName = <T extends { name: string | null }>(a: T, b: T) => (a.name ?? '').localeCompare(b.name ?? '')
  const current = view.libraries.find((l) => l.id === selected) ?? null

  const libraryItem = (l: Library, level: number) => (
    <li key={`l${l.id}`} role="treeitem" aria-level={level} aria-selected={selected === l.id}>
      <button
        type="button"
        className={`analysis-node analysis-item${selected === l.id ? ' is-selected' : ''}`}
        onClick={() => setSelected(l.id)}
      >
        {l.name ?? `Library ${l.id}`}{' '}
        <span className="analysis-muted library-count">
          {l.baselines.length} {l.baselines.length === 1 ? 'baseline' : 'baselines'}
        </span>
      </button>
    </li>
  )

  const folderItem = (f: LibraryFolder, level: number): React.ReactNode => {
    const sub = [...(kids.folders.get(f.id ?? '') ?? [])].sort(byName)
    const ls = [...(kids.libraries.get(f.id ?? '') ?? [])].sort(byName)
    return (
      <li key={`f${f.id}`} role="treeitem" aria-expanded aria-level={level}>
        <span className="analysis-node analysis-folder">
          {f.name ?? `Folder ${f.id}`} <span className="analysis-muted">{sub.length + ls.length}</span>
        </span>
        {(sub.length > 0 || ls.length > 0) && (
          <ul role="group">
            {sub.map((s) => folderItem(s, level + 1))}
            {ls.map((l) => libraryItem(l, level + 1))}
          </ul>
        )}
      </li>
    )
  }

  return (
    <div className="analysis-panel">
      <header className="analysis-header">
        <h2>
          Libraries{' '}
          <InfoTip label="Libraries">
            ALM’s libraries: a set of folders whose records a baseline captures at a moment in time. Read from ALM
            through its desktop interface; nothing here changes them. {view.libraries.length}{' '}
            {view.libraries.length === 1 ? 'library' : 'libraries'}.
          </InfoTip>
        </h2>
      </header>
      <div className="analysis-body dashboard-body">
        <nav className="analysis-tree" aria-label="Libraries">
          {view.libraries.length === 0 ? (
            <p className="analysis-muted">This project has no libraries.</p>
          ) : (
            <ul role="tree">
              {roots.sort(byName).map((f) => folderItem(f, 1))}
              {orphans.sort(byName).map((l) => libraryItem(l, 1))}
            </ul>
          )}
        </nav>
        <section className="analysis-detail" aria-label="Selected library">
          {current ? (
            <LibraryView library={current} />
          ) : (
            <p className="analysis-muted">Choose a library to see its content and baselines.</p>
          )}
        </section>
      </div>
    </div>
  )
}

function LibraryView({ library }: { library: Library }) {
  const fact = (label: string, value: string | null) => (
    <>
      <dt>{label}</dt>
      <dd>{value === null || value === '' ? '—' : value}</dd>
    </>
  )
  const unusable = library.parts.filter((p) => !p.recognised)
  return (
    <div className="analysis-item-detail">
      <h3>{library.name ?? `Library ${library.id}`}</h3>
      <dl className="analysis-facts">
        {fact('Created', library.created)}
        {fact('Created by', library.createdBy)}
        {fact('Description', library.description)}
      </dl>

      <h4 className="library-section">Content</h4>
      {library.parts.length === 0 ? (
        <p className="analysis-muted">This library has no content, so its baselines capture nothing.</p>
      ) : (
        <table className="summary-chart-table library-table">
          <thead>
            <tr>
              <th scope="col">Part</th>
              <th scope="col">Root</th>
            </tr>
          </thead>
          <tbody>
            {library.parts.map((p, i) => (
              <tr key={p.id ?? i}>
                <th scope="row">{p.name ?? '—'}</th>
                <td>{partRoot(p)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {unusable.length > 0 && (
        <p className="library-note" role="note">
          ALM records {unusable.length === 1 ? 'this part’s root' : 'these parts’ roots'} as “
          {[...new Set(unusable.map((p) => p.table ?? 'unknown'))].join('”, “')}” rather than a module folder, so a
          baseline cannot capture {unusable.length === 1 ? 'it' : 'them'}.
        </p>
      )}

      <h4 className="library-section">Baselines</h4>
      {library.baselines.length === 0 ? (
        <p className="analysis-muted">No baseline has been taken of this library.</p>
      ) : (
        <table className="summary-chart-table library-table">
          <thead>
            <tr>
              <th scope="col">Baseline</th>
              <th scope="col">State</th>
              <th scope="col">Created</th>
              <th scope="col">Created by</th>
              <th scope="col">Description</th>
            </tr>
          </thead>
          <tbody>
            {library.baselines.map((b, i) => {
              const s = stateLabel(b.state)
              return (
                <tr key={b.id ?? i}>
                  <th scope="row">{b.name ?? '—'}</th>
                  <td>
                    <span className={`badge badge-status ${TONE_CLASS[s.tone]}`.trimEnd()}>{s.label}</span>
                  </td>
                  <td>{b.created ?? '—'}</td>
                  <td>{b.createdBy ?? '—'}</td>
                  <td>{b.description ?? '—'}</td>
                </tr>
              )
            })}
          </tbody>
        </table>
      )}
    </div>
  )
}
