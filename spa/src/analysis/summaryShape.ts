import type { AnalysisGraph } from '../api/client.ts'

/** Named series before the rest fold into "Other" - eight slots, the last one neutral (dataviz: never a 9th hue). */
const MAX_NAMED = 7

export interface Series {
  key: string
  label: string
  /** CSS colour: a categorical slot, or the neutral "Other". */
  color: string
}

export interface Row {
  label: string
  total: number
  /** Count per series key. */
  parts: Map<string, number>
}

/** Rows in ALM's bucket order; series in ALM's order of first appearance, the eighth and beyond as "Other". */
export function shape(graph: AnalysisGraph): { series: Series[]; rows: Row[] } {
  const order: string[] = []
  const labelOf = new Map<string, string>()
  if (graph.groupBy) {
    for (const b of graph.buckets)
      for (const c of b.children)
        if (!labelOf.has(c.value)) {
          order.push(c.value)
          labelOf.set(c.value, c.label)
        }
  }
  const single = order.length === 0
  const fold = order.length > MAX_NAMED + 1
  const named = fold ? order.slice(0, MAX_NAMED) : order
  const OTHER = '\u0000other'
  const keyOf = (value: string) => (named.includes(value) ? value : OTHER)

  const series: Series[] = single
    ? [{ key: '', label: graph.x.label, color: 'var(--series-1)' }]
    : named.map((v, i) => ({ key: v, label: labelOf.get(v) ?? v, color: `var(--series-${i + 1})` }))
  if (fold) series.push({ key: OTHER, label: `Other (${order.length - MAX_NAMED})`, color: 'var(--text-muted)' })

  const rows: Row[] = graph.buckets.map((b) => {
    const parts = new Map<string, number>()
    if (single) parts.set('', b.size)
    else for (const c of b.children) parts.set(keyOf(c.value), (parts.get(keyOf(c.value)) ?? 0) + c.size)
    return { label: b.label, total: b.size, parts }
  })
  return { series, rows }
}
