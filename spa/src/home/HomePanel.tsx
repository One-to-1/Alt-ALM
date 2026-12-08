import { useCallback, useEffect, useRef, useState } from 'react'
import type { Census, Project } from '../api/client.ts'
import { ApiError, fetchCensus } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { ChangesCard, RecentCard } from './ChangeCards.tsx'
import { HealthCard } from './HealthCard.tsx'
import { QualityCard } from './QualityCard.tsx'
import { SchemaCard } from './SchemaCard.tsx'
import { CENSUS_LABELS, censusColumns, delta, parseFile, toFile, type CensusFile } from './census.ts'
import './HomePanel.css'

interface Props {
  projects: Project[]
  /** `DOMAIN/PROJECT` of the project picked in the header, marked in the table. */
  current: string | null
}

type Row = { state: 'loading' } | { state: 'ok'; census: Census } | { state: 'error'; message: string }

const key = (p: Project) => `${p.domain}/${p.project}`

/** At most this many projects are counted at once: each is thirteen reads, and the office shares one API key. */
const CONCURRENCY = 3

/**
 * My Homepage (P7b): Alt-ALM's landing page for testing integrations against ALM and migrating to and from it.
 * Read-only. First panel: the project census - the before/after fingerprint of a migration.
 */
export function HomePanel({ projects, current }: Props) {
  return (
    <div className="home-panel">
      <header className="home-header">
        <h2>
          My Homepage{' '}
          <InfoTip label="My Homepage">
            Checks for testing integrations against ALM and for migrating to and from it, read live from ALM. Nothing
            on this page writes to ALM.
          </InfoTip>
        </h2>
      </header>
      <CensusCard projects={projects} current={current} />
      {current ? (
        <div className="home-pair">
          {/* Keyed by project: a check and a feed belong to the project they were started on. */}
          <ChangesCard key={`c:${current}`} project={current} />
          <RecentCard key={`r:${current}`} project={current} />
        </div>
      ) : (
        <p className="home-muted">Pick a project in the header to check its changes.</p>
      )}
      {current && <QualityCard key={`q:${current}`} project={current} />}
      {projects.length > 0 && <SchemaCard key={`s:${current ?? ''}`} projects={projects} current={current} />}
      {current && <HealthCard key={`h:${current}`} project={current} />}
    </div>
  )
}

function CensusCard({ projects, current }: Props) {
  const [rows, setRows] = useState<Record<string, Row>>({})
  const [round, setRound] = useState(0)
  const [baseline, setBaseline] = useState<CensusFile | null>(null)
  const [baselineError, setBaselineError] = useState<string | null>(null)
  const fileInput = useRef<HTMLInputElement>(null)

  useEffect(() => {
    let cancelled = false
    const queue = [...projects]
    setRows(Object.fromEntries(projects.map((p) => [key(p), { state: 'loading' } as Row])))
    const worker = async () => {
      for (let p = queue.shift(); p; p = queue.shift()) {
        const k = key(p)
        try {
          const census = await fetchCensus(k)
          if (!cancelled) setRows((r) => ({ ...r, [k]: { state: 'ok', census } }))
        } catch (err) {
          const message = err instanceof ApiError ? (err.detail ?? err.message) : 'Could not be read.'
          if (!cancelled) setRows((r) => ({ ...r, [k]: { state: 'error', message } }))
        }
      }
    }
    void Promise.all(Array.from({ length: Math.min(CONCURRENCY, queue.length) }, worker))
    return () => {
      cancelled = true
    }
  }, [projects, round])

  const done = Object.values(rows).flatMap((r) => (r.state === 'ok' ? [r.census] : []))
  const loading = Object.values(rows).some((r) => r.state === 'loading')
  const columns = censusColumns(done)
  const then = new Map((baseline?.censuses ?? []).map((c) => [c.project, c]))

  const exportFile = useCallback(() => {
    const blob = new Blob([JSON.stringify(toFile(done), null, 2)], { type: 'application/json' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `alt-alm-census-${new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-')}.json`
    a.click()
    URL.revokeObjectURL(url)
  }, [done])

  const loadBaseline = async (file: File | undefined) => {
    if (!file) return
    try {
      setBaseline(parseFile(await file.text()))
      setBaselineError(null)
    } catch (err) {
      setBaseline(null)
      setBaselineError(err instanceof Error ? err.message : 'That file could not be read.')
    }
  }

  return (
    <section className="home-card" aria-labelledby="census-title">
      <div className="home-card-head">
        <h3 id="census-title">
          Project census{' '}
          <InfoTip label="Project census">
            How many of each record every enrolled project holds right now: ALM’s own total for each collection, one
            small read each. Export it before a migration or an integration run, then compare the live numbers against
            that file afterwards - every cell that moved shows by how much. Deleted records only show as a lower
            count; ALM does not say which ones went.
          </InfoTip>
        </h3>
        <div className="home-card-actions">
          <button type="button" className="btn" onClick={() => setRound((n) => n + 1)} disabled={loading}>
            {loading ? 'Counting…' : 'Count again'}
          </button>
          <button type="button" className="btn" onClick={exportFile} disabled={loading || done.length === 0}>
            Export JSON
          </button>
          <button type="button" className="btn" onClick={() => fileInput.current?.click()}>
            Compare with a file…
          </button>
          {baseline && (
            <button type="button" className="btn btn-quiet" onClick={() => setBaseline(null)}>
              Stop comparing
            </button>
          )}
          <input
            ref={fileInput}
            type="file"
            accept="application/json,.json"
            className="sr-only"
            tabIndex={-1}
            aria-hidden="true"
            onChange={(e) => {
              void loadBaseline(e.target.files?.[0])
              e.target.value = ''
            }}
          />
        </div>
      </div>

      {baselineError && (
        <p className="home-note home-note-error" role="alert">
          {baselineError}
        </p>
      )}
      {baseline && (
        <p className="home-note" role="status">
          Comparing with a census exported {baseline.exportedAt ? new Date(baseline.exportedAt).toLocaleString() : 'at an unknown time'}.
          A signed number is the change since then.
        </p>
      )}

      <div className="home-table-wrap">
        <table className="home-table">
          <thead>
            <tr>
              <th scope="col">Project</th>
              {columns.map((c) => (
                <th scope="col" key={c}>
                  {CENSUS_LABELS[c] ?? c}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {projects.map((p) => {
              const k = key(p)
              const row = rows[k]
              const now = row?.state === 'ok' ? row.census : undefined
              const before = then.get(k)
              return (
                <tr key={k} className={k === current ? 'is-current' : undefined}>
                  <th scope="row">
                    {p.project}
                    {baseline && !before && <span className="home-muted"> · not in the file</span>}
                  </th>
                  {row?.state === 'error' ? (
                    <td colSpan={columns.length} className="home-cell-error">
                      {row.message}
                    </td>
                  ) : (
                    columns.map((c) => {
                      if (!now) return <td key={c} className="home-muted">…</td>
                      const err = now.errors[c]
                      if (err) {
                        return (
                          <td key={c} className="home-cell-error" title={err}>
                            not read
                          </td>
                        )
                      }
                      const d = baseline ? delta(now, before, c) : null
                      return (
                        <td key={c} className={d ? 'is-changed' : undefined}>
                          {now.counts[c]?.toLocaleString() ?? '—'}
                          {d !== null && d !== 0 && (
                            <span className="home-delta">{d > 0 ? `+${d.toLocaleString()}` : `−${(-d).toLocaleString()}`}</span>
                          )}
                        </td>
                      )
                    })
                  )}
                </tr>
              )
            })}
          </tbody>
        </table>
      </div>
      {done.length > 0 && (
        <p className="home-muted home-foot">
          Read {new Date(done.map((c) => c.readAt).sort()[0]).toLocaleString()}
          {done.length < projects.length ? ` · ${done.length} of ${projects.length} projects` : ''}.
        </p>
      )}
    </section>
  )
}
