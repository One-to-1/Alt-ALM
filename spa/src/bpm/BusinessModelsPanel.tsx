import { useEffect, useMemo, useState } from 'react'
import type { BpmElement, BpmFolder, BpmModel, BpmModelDetail, BpmTree } from '../api/client.ts'
import { ApiError, fetchBpmModel, fetchBpmTree } from '../api/client.ts'
import { EmptyState } from '../shell/EmptyState.tsx'
import { InfoTip } from '../shell/InfoTip.tsx'
import { BpmDiagram } from './BpmDiagram.tsx'
import '../analysis/AnalysisPanel.css'
import './BusinessModels.css'

interface Props {
  /** `DOMAIN/PROJECT`. */
  project: string
}

function errorText(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.detail ?? err.message
  return fallback
}

/**
 * ALM's Business Models (probe 67), read-only: the folder tree and its models, and a model drawn from the diagram ALM
 * imported, with its paths and every element. REST has only the folders; the models come through the OTA sidecar, so
 * a server without one says so here instead of showing an empty module.
 */
export function BusinessModelsPanel({ project }: Props) {
  const [tree, setTree] = useState<BpmTree | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [selected, setSelected] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchBpmTree(project).then(
      (t) => {
        if (cancelled) return
        setTree(t)
        if (t.models.length === 1) setSelected(t.models[0].id)
      },
      (err) => {
        if (!cancelled) setError(errorText(err, 'The business models could not be read.'))
      },
    )
    return () => {
      cancelled = true
    }
  }, [project])

  const kids = useMemo(() => {
    const folders = new Map<string, BpmFolder[]>()
    const models = new Map<string, BpmModel[]>()
    for (const f of tree?.folders ?? []) if (f.parentId) folders.set(f.parentId, [...(folders.get(f.parentId) ?? []), f])
    for (const m of tree?.models ?? []) if (m.parentId) models.set(m.parentId, [...(models.get(m.parentId) ?? []), m])
    return { folders, models }
  }, [tree])

  if (error) {
    return (
      <div className="analysis-panel">
        <EmptyState title="Business Models could not be read">{error}</EmptyState>
      </div>
    )
  }
  if (!tree) {
    return (
      <div className="analysis-panel">
        <p className="analysis-muted" role="status">
          Loading the business models…
        </p>
      </div>
    )
  }

  const folderIds = new Set(tree.folders.map((f) => f.id))
  const roots = tree.folders.filter((f) => !f.parentId || !folderIds.has(f.parentId))
  // A model whose folder REST did not return still belongs on screen.
  const orphans = tree.models.filter((m) => !m.parentId || !folderIds.has(m.parentId))
  const byName = <T extends { name: string | null }>(a: T, b: T) => (a.name ?? '').localeCompare(b.name ?? '')

  const modelItem = (m: BpmModel, level: number) => (
    <li key={`m${m.id}`} role="treeitem" aria-level={level} aria-selected={selected === m.id}>
      <button
        type="button"
        className={`analysis-node analysis-item${selected === m.id ? ' is-selected' : ''}`}
        onClick={() => setSelected(m.id)}
      >
        {m.name ?? `Model ${m.id}`} <span className="analysis-muted">{m.notation ?? ''}</span>
      </button>
    </li>
  )

  const folderItem = (f: BpmFolder, level: number): React.ReactNode => {
    const sub = [...(kids.folders.get(f.id) ?? [])].sort(byName)
    const ms = [...(kids.models.get(f.id) ?? [])].sort(byName)
    return (
      <li key={`f${f.id}`} role="treeitem" aria-expanded aria-level={level}>
        <span className="analysis-node analysis-folder">
          {f.name ?? `Folder ${f.id}`} <span className="analysis-muted">{sub.length + ms.length}</span>
        </span>
        {(sub.length > 0 || ms.length > 0) && (
          <ul role="group">
            {sub.map((s) => folderItem(s, level + 1))}
            {ms.map((m) => modelItem(m, level + 1))}
          </ul>
        )}
      </li>
    )
  }

  return (
    <div className="analysis-panel">
      <header className="analysis-header">
        <h2>
          Business Models{' '}
          <InfoTip label="Business Models">
            ALM’s imported business process models (BPMN and EPC), drawn as ALM stored them. Read from ALM through
            its desktop interface; nothing here changes them. {tree.models.length}{' '}
            {tree.models.length === 1 ? 'model' : 'models'}.
          </InfoTip>
        </h2>
      </header>
      <div className="analysis-body dashboard-body">
        <nav className="analysis-tree" aria-label="Business models">
          {tree.models.length === 0 ? (
            <p className="analysis-muted">This project has no business models.</p>
          ) : (
            <ul role="tree">
              {roots.sort(byName).map((f) => folderItem(f, 1))}
              {orphans.sort(byName).map((m) => modelItem(m, 1))}
            </ul>
          )}
        </nav>
        <section className="analysis-detail" aria-label="Selected model">
          {selected ? (
            <ModelView key={selected} project={project} id={selected} />
          ) : tree.models.length === 0 ? (
            // Not "choose a model" when there is none to choose (polish pass, 2026-12-09).
            <EmptyState title="No business models in this project">
              <p>Models imported into ALM&rsquo;s Business Models module appear here.</p>
            </EmptyState>
          ) : (
            <p className="analysis-muted">Choose a model to see its diagram.</p>
          )}
        </section>
      </div>
    </div>
  )
}

function ModelView({ project, id }: { project: string; id: string }) {
  const [detail, setDetail] = useState<BpmModelDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [picked, setPicked] = useState<BpmElement | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchBpmModel(project, id).then(
      (d) => {
        if (!cancelled) setDetail(d)
      },
      (err) => {
        if (!cancelled) setError(errorText(err, 'This model could not be read.'))
      },
    )
    return () => {
      cancelled = true
    }
  }, [project, id])

  if (error) return <p className="analysis-muted" role="alert">{error}</p>
  if (!detail) return <p className="analysis-muted" role="status">Loading…</p>

  const { model, elements, paths } = detail
  const fact = (label: string, value: string | number | null) => (
    <>
      <dt>{label}</dt>
      <dd>{value === null || value === '' ? '—' : value}</dd>
    </>
  )
  return (
    <div className="analysis-item-detail">
      <h3>{model.name ?? `Model ${model.id}`}</h3>
      <dl className="analysis-facts">
        {fact('Notation', [model.notation, model.notationVersion].filter(Boolean).join(' ') || null)}
        {fact('Author', model.author)}
        {fact('Status', model.status)}
        {fact('Activities', model.activities)}
        {fact('Paths', model.paths)}
        {fact('Imported', [model.importDate, model.sourceFile].filter(Boolean).join(' from ') || null)}
      </dl>
      <BpmDiagram elements={elements} selected={picked?.id ?? null} onSelect={setPicked} />
      {picked && (
        <dl className="analysis-facts bpm-picked" aria-live="polite">
          {fact('Element', picked.name)}
          {fact('Type', picked.type)}
          {fact('Status', picked.status)}
          {fact('Testable', picked.testable)}
          {fact('Represented by requirement', picked.requirementId)}
        </dl>
      )}
      <h4 className="bpm-section">Paths</h4>
      {paths.length === 0 ? (
        <p className="analysis-muted">ALM has no paths for this model.</p>
      ) : (
        <table className="summary-chart-table">
          <thead>
            <tr>
              <th scope="col">Path</th>
              <th scope="col">Activities</th>
              <th scope="col">Status</th>
              <th scope="col">Requirement</th>
            </tr>
          </thead>
          <tbody>
            {paths.map((p, i) => (
              <tr key={p.id ?? i}>
                <th scope="row">{p.name ?? '—'}</th>
                <td>{p.activities ?? '—'}</td>
                <td>{p.status ?? '—'}</td>
                <td>{p.requirementId ?? '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <details className="bpm-elements">
        <summary>All {elements.length} elements</summary>
        <table className="summary-chart-table">
          <thead>
            <tr>
              <th scope="col">Element</th>
              <th scope="col">Type</th>
              <th scope="col">Status</th>
            </tr>
          </thead>
          <tbody>
            {elements.map((e, i) => (
              <tr key={e.id ?? i}>
                <th scope="row">{e.name ?? '—'}</th>
                <td>{e.type ?? '—'}</td>
                <td>{e.status ?? '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </details>
    </div>
  )
}
