import { useEffect, useState } from 'react'
import type { AnalysisGraph } from '../api/client.ts'
import { ApiError, fetchAnalysisGraph } from '../api/client.ts'
import { SummaryChart } from './SummaryChart.tsx'
import { TimeChart } from './TimeChart.tsx'

/** Draws an analysis item's graph from ALM's own counts, or says plainly why it cannot be drawn faithfully. */
export function GraphView({ project, id }: { project: string; id: string }) {
  const [graph, setGraph] = useState<AnalysisGraph | null>(null)
  const [reason, setReason] = useState<string | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchAnalysisGraph(project, id).then(
      (g) => {
        if (!cancelled) setGraph(g)
      },
      (err) => {
        if (cancelled) return
        setReason(
          err instanceof ApiError && err.status === 422 && err.detail
            ? err.detail
            : 'The counts for this graph could not be read.',
        )
      },
    )
    return () => {
      cancelled = true
    }
  }, [project, id])

  if (reason) return <p className="analysis-muted" role="status">{reason}</p>
  if (!graph) return <p className="analysis-muted" role="status">Counting…</p>
  return graph.kind === 'progress' || graph.kind === 'trend' ? <TimeChart graph={graph} /> : <SummaryChart graph={graph} />
}
