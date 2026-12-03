import { useState } from 'react'
import type { AnalysisGraph } from '../api/client.ts'
import { shape } from './summaryShape.ts'

/**
 * An ALM Summary graph as horizontal stacked bars: one bar per X-axis value, split by the group-by field.
 *
 * Horizontal because X-axis values are names (users, statuses) that do not fit under a vertical bar. Colour is
 * assigned in ALM's own order of the group values, never by rank, and is never the only signal: a legend names each
 * series, every bar carries its total, every segment its value on hover, and the table view holds every number.
 */
export function SummaryChart({ graph }: { graph: AnalysisGraph }) {
  const [table, setTable] = useState(false)
  const { series, rows } = shape(graph)
  const max = Math.max(1, ...rows.map((r) => r.total))
  const total = rows.reduce((n, r) => n + r.total, 0)
  const grouped = graph.groupBy !== null && series.length > 1

  if (rows.length === 0) {
    return (
      <p className="analysis-muted" role="status">
        {graph.note && (
          <>
            {graph.note}{' '}
          </>
        )}
        No {graph.collection} to count
        {graph.filters.length > 0 &&
          ` where ${graph.filters.map((f) => `${f.label} is ${f.condition}`).join(' and ')}`}
        .
      </p>
    )
  }

  return (
    <figure className="summary-chart">
      <figcaption className="summary-chart-caption">
        {graph.collection} by <strong>{graph.x.label}</strong>
        {graph.groupBy && (
          <>
            , split by <strong>{graph.groupBy.label}</strong>
          </>
        )}{' '}
        <span className="analysis-muted">· {total} in all</span>
        {graph.filters.length > 0 && (
          <span className="summary-chart-filter">
            Only where{' '}
            {graph.filters.map((f, i) => (
              <span key={f.field}>
                {i > 0 && ' and '}
                {f.label} is <code>{f.condition}</code>
              </span>
            ))}
          </span>
        )}
        {graph.note && <span className="summary-chart-filter summary-chart-note">{graph.note}</span>}
        <button type="button" className="btn summary-chart-toggle" onClick={() => setTable((t) => !t)}>
          {table ? 'Show chart' : 'Show table'}
        </button>
      </figcaption>

      {table ? (
        <table className="summary-chart-table">
          <thead>
            <tr>
              <th scope="col">{graph.x.label}</th>
              {grouped && series.map((s) => <th scope="col" key={s.key}>{s.label}</th>)}
              <th scope="col">Total</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.label}>
                <th scope="row">{r.label}</th>
                {grouped && series.map((s) => <td key={s.key}>{r.parts.get(s.key) ?? 0}</td>)}
                <td>{r.total}</td>
              </tr>
            ))}
          </tbody>
        </table>
      ) : (
        <>
          {grouped && (
            <ul className="summary-chart-legend" aria-label="Legend">
              {series.map((s) => (
                <li key={s.key}>
                  <span className="summary-chart-swatch" style={{ background: s.color }} aria-hidden="true" />
                  {s.label}
                </li>
              ))}
            </ul>
          )}
          <div
            className="summary-chart-bars"
            role="img"
            aria-label={`${graph.collection} by ${graph.x.label}: ${rows.map((r) => `${r.label} ${r.total}`).join(', ')}`}
          >
            {rows.map((r) => (
              <div className="summary-chart-row" key={r.label}>
                <span className="summary-chart-label" title={r.label}>
                  {r.label}
                </span>
                <span className="summary-chart-track">
                  <span className="summary-chart-bar" style={{ width: `${(r.total / max) * 100}%` }}>
                    {series
                      .filter((s) => (r.parts.get(s.key) ?? 0) > 0)
                      .map((s) => {
                        const n = r.parts.get(s.key) ?? 0
                        return (
                          <span
                            key={s.key}
                            className="summary-chart-segment"
                            style={{ flexGrow: n, background: s.color }}
                            title={grouped ? `${r.label} · ${s.label}: ${n}` : `${r.label}: ${n}`}
                          />
                        )
                      })}
                  </span>
                  <span className="summary-chart-total">{r.total}</span>
                </span>
              </div>
            ))}
          </div>
        </>
      )}
    </figure>
  )
}
