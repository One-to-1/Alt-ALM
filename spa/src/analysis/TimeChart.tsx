import { useState } from 'react'
import type { AnalysisGraph } from '../api/client.ts'
import { shape } from './summaryShape.ts'

/** Plot geometry in viewBox units; the SVG scales to its container's width. */
const W = 640
const H = 220
const PAD = { top: 12, right: 16, bottom: 28, left: 40 }

/** A "nice" ceiling for the y axis: 1, 2 or 5 times a power of ten, at least the largest value. */
function niceMax(max: number): number {
  if (max <= 4) return Math.max(1, max)
  const pow = 10 ** Math.floor(Math.log10(max))
  for (const step of [1, 2, 5, 10]) if (step * pow >= max) return step * pow
  return 10 * pow
}

/** `2026-12-03` -> `Dec 3`. The date is ALM's day; no time zone is applied to it. */
function shortDate(iso: string): string {
  const [y, m, d] = iso.split('-').map(Number)
  if (!y || !m || !d) return iso
  return new Date(Date.UTC(y, m - 1, d)).toLocaleDateString(undefined, { month: 'short', day: 'numeric', timeZone: 'UTC' })
}

/**
 * An ALM Progress or Trend graph (probe 66) as lines over days: one line per group-by value, in ALM's order and colour
 * slots, never the only signal - a legend names every series, the crosshair reads every value for a day, and the
 * table view holds every number. Progress counts records on each day; Trend counts changes to the field.
 */
export function TimeChart({ graph }: { graph: AnalysisGraph }) {
  const [table, setTable] = useState(false)
  const [hover, setHover] = useState<number | null>(null)
  const { series, rows } = shape(graph)
  const trend = graph.kind === 'trend'
  const field = graph.groupBy?.label ?? 'the field'

  const caption = (
    <>
      {trend ? (
        <>
          changes to <strong>{field}</strong>, by day
        </>
      ) : (
        <>
          {graph.collection} by day
          {graph.groupBy && (
            <>
              , split by <strong>{graph.groupBy.label}</strong>
            </>
          )}
        </>
      )}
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
    </>
  )

  if (rows.length === 0) {
    return (
      <p className="analysis-muted" role="status">
        {trend ? 'ALM recorded no changes in this period' : `No ${graph.collection} in this period`}
        {graph.filters.length > 0 &&
          ` where ${graph.filters.map((f) => `${f.label} is ${f.condition}`).join(' and ')}`}
        .
      </p>
    )
  }

  const grouped = graph.groupBy !== null && series.length > 1
  const top = niceMax(Math.max(0, ...rows.flatMap((r) => series.map((s) => r.parts.get(s.key) ?? 0))))
  const plotW = W - PAD.left - PAD.right
  const plotH = H - PAD.top - PAD.bottom
  const x = (i: number) => PAD.left + (rows.length === 1 ? plotW / 2 : (i / (rows.length - 1)) * plotW)
  const y = (v: number) => PAD.top + plotH - (v / top) * plotH
  const ticks = [0, top / 2, top].filter((t, i, all) => all.indexOf(t) === i)
  const labelEvery = Math.max(1, Math.ceil(rows.length / 6))
  // Every labelEvery-th day, and always the last - dropping the regular label just before it when that one would
  // sit within half a step and crowd it.
  const last = rows.length - 1
  const lastRegular = last - (last % labelEvery)
  const labelled = (i: number) =>
    i === last || (i % labelEvery === 0 && !(i === lastRegular && i !== 0 && last - i <= labelEvery / 2))

  const onMove = (e: React.PointerEvent<SVGRectElement>) => {
    const box = e.currentTarget.getBoundingClientRect()
    const fraction = (e.clientX - box.left) / box.width
    setHover(Math.min(rows.length - 1, Math.max(0, Math.round(fraction * (rows.length - 1)))))
  }

  return (
    <figure className="summary-chart time-chart">
      <figcaption className="summary-chart-caption">
        {caption}
        <button type="button" className="btn summary-chart-toggle" onClick={() => setTable((t) => !t)}>
          {table ? 'Show chart' : 'Show table'}
        </button>
      </figcaption>

      {table ? (
        <table className="summary-chart-table">
          <thead>
            <tr>
              <th scope="col">Date</th>
              {grouped && series.map((s) => <th scope="col" key={s.key}>{s.label}</th>)}
              <th scope="col">{trend ? 'Changes' : 'Total'}</th>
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
                  <span className="time-chart-key" style={{ background: s.color }} aria-hidden="true" />
                  {s.label}
                </li>
              ))}
            </ul>
          )}
          <div className="time-chart-plot">
            <svg
              viewBox={`0 0 ${W} ${H}`}
              role="img"
              aria-label={`${trend ? `Changes to ${field}` : graph.collection} by day, ${rows[0].label} to ${
                rows[rows.length - 1].label
              }: ${series.map((s) => `${s.label} ${rows[rows.length - 1].parts.get(s.key) ?? 0}`).join(', ')} on the last day`}
            >
              {ticks.map((t) => (
                <g key={t}>
                  <line className="time-chart-grid" x1={PAD.left} x2={W - PAD.right} y1={y(t)} y2={y(t)} />
                  <text className="time-chart-tick" x={PAD.left - 6} y={y(t)} textAnchor="end" dominantBaseline="middle">
                    {t}
                  </text>
                </g>
              ))}
              {rows.map((r, i) =>
                labelled(i) ? (
                  <text key={r.label} className="time-chart-tick" x={x(i)} y={H - 8} textAnchor="middle">
                    {shortDate(r.label)}
                  </text>
                ) : null,
              )}
              {series.map((s) => {
                const points = rows.map((r, i) => `${x(i)},${y(r.parts.get(s.key) ?? 0)}`)
                return rows.length === 1 ? (
                  <circle key={s.key} cx={x(0)} cy={y(rows[0].parts.get(s.key) ?? 0)} r={4} fill={s.color} />
                ) : (
                  <polyline key={s.key} className="time-chart-line" points={points.join(' ')} stroke={s.color} />
                )
              })}
              {hover !== null && (
                <g className="time-chart-hover">
                  <line x1={x(hover)} x2={x(hover)} y1={PAD.top} y2={PAD.top + plotH} />
                  {series.map((s) => (
                    <circle key={s.key} cx={x(hover)} cy={y(rows[hover].parts.get(s.key) ?? 0)} r={4} fill={s.color} />
                  ))}
                </g>
              )}
              <rect
                className="time-chart-hit"
                x={PAD.left}
                y={PAD.top}
                width={plotW}
                height={plotH}
                onPointerMove={onMove}
                onPointerLeave={() => setHover(null)}
              />
            </svg>
            {hover !== null && (
              <div
                className="time-chart-tooltip"
                role="status"
                style={{ left: `${(x(hover) / W) * 100}%` }}
              >
                <strong>{rows[hover].label}</strong>
                {series.map((s) => (
                  <span key={s.key}>
                    <span className="time-chart-key" style={{ background: s.color }} aria-hidden="true" />
                    {s.label}: {rows[hover].parts.get(s.key) ?? 0}
                  </span>
                ))}
              </div>
            )}
          </div>
        </>
      )}
    </figure>
  )
}
