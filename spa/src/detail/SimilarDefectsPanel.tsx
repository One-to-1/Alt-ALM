import { useState } from 'react'
import type { LinkTarget, SimilarDefects } from '../api/client.ts'
import { ApiError, fetchSimilarDefects, fetchSimilarDefectsToText } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { StatusBadge } from './StatusBadge.tsx'
import './RunPanel.css'

/** The ratios offered. ALM's own default is UNVERIFIED; 50 kept the sandbox's list short and on topic (probe 59). */
const RATIOS = [10, 30, 50, 70, 90]

interface Props {
  project: string
  defectId: string
  onNavigate: (target: LinkTarget) => void
}

/**
 * ALM's Find Similar Defects (#108) - OTA only, through the server's sidecar. On request, not on open: each search
 * is an OTA connection on the server, and most visits to a defect do not need one.
 */
export function SimilarDefectsPanel({ project, defectId, onNavigate }: Props) {
  const [ratio, setRatio] = useState(50)
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<SimilarDefects | null>(null)
  const [error, setError] = useState<string | null>(null)

  async function find() {
    setBusy(true)
    setError(null)
    try {
      setResult(await fetchSimilarDefects(project, defectId, ratio))
    } catch (err) {
      setResult(null)
      if (err instanceof ApiError && err.status === 503) {
        setError('This server does not have Alt-ALM’s Windows add-on for ALM (the OTA sidecar), so ALM cannot be asked for similar defects here.')
      } else {
        const detail = err instanceof ApiError && err.detail ? `: ${err.detail}` : '.'
        setError(`ALM’s desktop API could not search${detail}`)
      }
    }
    setBusy(false)
  }

  return (
    <div className="run-panel">
      <div className="run-head">
        <label>
          Similarity{' '}
          <select value={ratio} onChange={(e) => setRatio(Number(e.target.value))} disabled={busy}>
            {RATIOS.map((r) => (
              <option key={r} value={r}>
                {r}%
              </option>
            ))}
          </select>
        </label>{' '}
        <button type="button" className="btn" onClick={() => void find()} disabled={busy}>
          {busy ? 'Searching…' : 'Find similar defects'}
        </button>{' '}
        <InfoTip label="similar defects">
          ALM compares this defect’s summary with every other defect’s and lists those at least this similar. A
          higher percentage means fewer, closer matches. ALM gives no score, so the list is in ALM’s own order, which
          on the test project put the closest first. Nothing in ALM is changed.
        </InfoTip>
      </div>

      {error && (
        <p className="run-muted" role="alert">
          {error}
        </p>
      )}

      {result && result.items.length === 0 && (
        <p className="run-muted" role="status">
          No defect is at least {result.ratio}% similar to this one.
        </p>
      )}

      {result && result.items.length > 0 && (
        <>
          <p className="run-muted" role="status">
            {result.total} {result.total === 1 ? 'defect is' : 'defects are'} at least {result.ratio}% similar
            {result.total > result.items.length ? ` — showing the first ${result.items.length}` : ''}.
          </p>
          <table className="run-table">
            <thead>
              <tr>
                <th scope="col">ID</th>
                <th scope="col">Summary</th>
                <th scope="col">Status</th>
                <th scope="col">Severity</th>
              </tr>
            </thead>
            <tbody>
              {result.items.map((d) => (
                <tr key={d.id}>
                  <td className="run-muted">{d.id}</td>
                  <td>
                    <button
                      type="button"
                      className="run-link"
                      onClick={() =>
                        onNavigate({ entity: 'defect', collection: 'defects', id: d.id, name: d.name ?? '' })
                      }
                    >
                      {d.name ?? `Defect ${d.id}`}
                    </button>
                  </td>
                  <td>{d.status ? <StatusBadge status={d.status} /> : '—'}</td>
                  <td className="run-muted">{d.severity ?? '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </div>
  )
}

/** The ratio a pre-filing check uses: strict enough that a hit is worth reading before pressing Create. */
const CHECK_RATIO = 50

/**
 * "Check for similar defects" on the New Defect form: ALM's text search over existing summaries and descriptions,
 * on the summary typed so far. Advisory only - it never blocks Create, and a missing sidecar just says so.
 */
export function SimilarTextCheck({ project, text }: { project: string; text: string }) {
  const [busy, setBusy] = useState(false)
  const [result, setResult] = useState<SimilarDefects | null>(null)
  const [error, setError] = useState<string | null>(null)
  const pattern = text.trim()

  async function check() {
    setBusy(true)
    setError(null)
    try {
      setResult(await fetchSimilarDefectsToText(project, pattern, CHECK_RATIO))
    } catch (err) {
      setResult(null)
      setError(
        err instanceof ApiError && err.status === 503
          ? 'This server does not have Alt-ALM’s Windows add-on for ALM (the OTA sidecar), so ALM cannot be asked for similar defects here.'
          : 'ALM could not be asked for similar defects just now.',
      )
    }
    setBusy(false)
  }

  return (
    <div className="similar-check">
      <button type="button" className="btn" onClick={() => void check()} disabled={busy || pattern === ''}>
        {busy ? 'Checking…' : 'Check for similar defects'}
      </button>{' '}
      <InfoTip label="check for similar defects">
        Asks ALM for existing defects whose summary or description is at least {CHECK_RATIO}% like the summary
        typed here, so a duplicate can be spotted before it is filed. It does not stop you creating this one.
      </InfoTip>
      {error && (
        <p className="run-muted" role="alert">
          {error}
        </p>
      )}
      {result && (
        <p className="run-muted" role="status">
          {result.total === 0
            ? 'No existing defect looks like this one.'
            : `${result.total} existing ${result.total === 1 ? 'defect looks' : 'defects look'} like this one:`}
        </p>
      )}
      {result && result.items.length > 0 && (
        <ul className="similar-check-list">
          {result.items.slice(0, 10).map((d) => (
            <li key={d.id}>
              <span className="run-muted">{d.id}</span> {d.name ?? `Defect ${d.id}`}
              {d.status ? <span className="run-muted"> · {d.status}</span> : null}
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}
