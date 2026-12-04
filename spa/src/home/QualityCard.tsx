import { useState } from 'react'
import type { QualityFinding, QualityReport } from '../api/client.ts'
import { ApiError, fetchQuality } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { describe } from './quality.ts'

const KIND: Record<QualityFinding['kind'], string> = {
  orphan: 'Broken reference',
  duplicate: 'Same name',
  'empty-required': 'Required but empty',
}

/**
 * Data quality (P7b #5): what a migration or an import would trip over, found first. One check reads every record of
 * the main collections once (ids, names, references and required fields only), so it runs on demand, not on load.
 */
export function QualityCard({ project }: { project: string }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [report, setReport] = useState<QualityReport | null>(null)
  const [took, setTook] = useState(0)

  const run = async () => {
    setBusy(true)
    setError(null)
    const started = performance.now()
    try {
      setReport(await fetchQuality(project))
      setTook(performance.now() - started)
    } catch (err) {
      setError(err instanceof ApiError ? (err.detail ?? err.message) : 'The check could not be run.')
    } finally {
      setBusy(false)
    }
  }

  const rows = report ? Object.values(report.checkedRows).reduce((a, b) => a + b, 0) : 0
  const unchecked = report ? Object.entries(report.errors) : []
  const affected = report ? report.findings.reduce((a, f) => a + f.count, 0) : 0

  return (
    <section className="home-card" aria-labelledby="quality-title">
      <div className="home-card-head">
        <h3 id="quality-title">
          Data quality{' '}
          <InfoTip label="Data quality">
            Three checks a migration or another system’s import tends to fail on. <b>Broken reference</b>: a field
            that points at a record that is not there (an instance of a deleted test, a test in a missing folder, a
            link to a gone defect). <b>Same name</b>: two records with the same name under the same parent - defects
            across the whole project. <b>Required but empty</b>: a field the project marks required that a record
            leaves blank; ALM lets REST writes skip workflow, so these exist. Reads every record of the main
            collections once (ids, names, references and required fields only), up to 20,000 per collection.
          </InfoTip>
        </h3>
        <div className="home-card-actions">
          <button type="button" className="btn" onClick={run} disabled={busy}>
            {busy ? 'Checking…' : report ? 'Check again' : 'Run the checks'}
          </button>
        </div>
      </div>

      {error && (
        <p className="home-note home-note-error" role="alert">
          {error}
        </p>
      )}
      {!report && !error && !busy && (
        <p className="home-muted">Not run yet. A check reads every record once, so it runs only when asked.</p>
      )}

      {report && (
        <>
          <p className="home-note" role="status">
            {report.findings.length === 0
              ? `No problems found in ${rows.toLocaleString()} records across ${Object.keys(report.checkedRows).length} collections.`
              : `${report.findings.length} ${report.findings.length === 1 ? 'problem' : 'problems'} affecting ${affected.toLocaleString()} ${
                  affected === 1 ? 'record' : 'records'
                }, in ${rows.toLocaleString()} records checked.`}{' '}
            <span className="home-muted">
              Read {new Date(report.readAt).toLocaleTimeString()} in {(took / 1000).toFixed(1)} s.
            </span>
          </p>
          {unchecked.length > 0 && (
            <div className="home-note home-note-error" role="alert">
              Not checked - references into these are not judged either:
              <ul>
                {unchecked.map(([c, why]) => (
                  <li key={c}>
                    <strong>{c}</strong>: {why}
                  </li>
                ))}
              </ul>
            </div>
          )}
          {report.findings.length > 0 && (
            <div className="home-table-wrap">
              <table className="home-table home-diff home-quality">
                <thead>
                  <tr>
                    <th scope="col">Problem</th>
                    <th scope="col">Collection</th>
                    <th scope="col">Field</th>
                    <th scope="col">Records</th>
                    <th scope="col">Examples</th>
                  </tr>
                </thead>
                <tbody>
                  {report.findings.map((f) => (
                    <tr key={`${f.kind}:${f.collection}:${f.field}`}>
                      <th scope="row">{KIND[f.kind]}</th>
                      <td>{f.collection}</td>
                      <td>
                        {f.kind === 'empty-required' && f.target ? `${f.target} ` : ''}
                        <span className="home-id">{f.field}</span>
                      </td>
                      <td>{f.count.toLocaleString()}</td>
                      <td className="home-ids">
                        <details>
                          <summary>{describe(f)}</summary>
                          <ul>
                            {f.samples.map((s, i) => (
                              <li key={`${s.id}:${i}`}>
                                <span className="home-id">#{s.id ?? '?'}</span> {s.name ?? ''}
                                {s.detail && <span className="home-muted"> - {s.detail}</span>}
                              </li>
                            ))}
                          </ul>
                          {f.count > f.samples.length && (
                            <p className="home-muted home-foot">
                              First {f.samples.length} of {f.count.toLocaleString()}.
                            </p>
                          )}
                        </details>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
    </section>
  )
}
