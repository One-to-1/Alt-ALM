import type { DryRunPreview } from '../api/client.ts'

/**
 * What a run would write, before it writes anything: rows per collection, the first row of each in
 * the exact field order the write sends (probe 4: order is load-bearing), every problem, and every
 * assumption the server could not verify.
 */
export function PreviewView({ preview }: { preview: DryRunPreview }) {
  const counts = Object.entries(preview.counts).filter(([, n]) => n > 0)
  const total = counts.reduce((sum, [, n]) => sum + n, 0)
  return (
    <div className="gen-preview">
      <p className="gen-meta">
        <strong>{total}</strong> rows · about {preview.estimatedRequests} requests · seed{' '}
        <code>{preview.seed}</code> · dates relative to {preview.dateAnchor ?? 'today'} · run{' '}
        <code>{preview.runId}</code>
      </p>

      {preview.problems.length > 0 && (
        <div className="gen-problems" role="alert">
          <strong>
            {preview.problems.length} problem{preview.problems.length === 1 ? '' : 's'} — this plan
            cannot be run as it is
          </strong>
          <ul>
            {preview.problems.map((p, i) => (
              <li key={i}>
                <code>{p.nodeKey}</code> {p.field && <code>{p.field}</code>} {p.code}: {p.detail}
              </li>
            ))}
          </ul>
        </div>
      )}

      <table className="gen-counts">
        <caption className="sr-only">Rows per collection</caption>
        <thead>
          <tr>
            <th scope="col">Collection</th>
            <th scope="col">Rows</th>
          </tr>
        </thead>
        <tbody>
          {counts.map(([collection, n]) => (
            <tr key={collection}>
              <td>{collection}</td>
              <td>{n}</td>
            </tr>
          ))}
        </tbody>
      </table>

      <details className="gen-samples">
        <summary>First row of each collection, in wire order</summary>
        {Object.entries(preview.samples).map(([collection, fields]) => (
          <section key={collection} className="gen-sample" aria-label={`Sample ${collection}`}>
            <h4>{collection}</h4>
            <dl>
              {fields.map((f) => (
                <div key={f.field} className="gen-sample-field">
                  <dt>{f.field}</dt>
                  <dd>{f.values.join(', ')}</dd>
                </div>
              ))}
            </dl>
          </section>
        ))}
      </details>

      {preview.unverified.length > 0 && (
        <details className="gen-unverified">
          <summary>{preview.unverified.length} unverified assumption(s)</summary>
          <ul>
            {preview.unverified.map((u, i) => (
              <li key={i}>{u}</li>
            ))}
          </ul>
        </details>
      )}
    </div>
  )
}
