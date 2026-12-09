import { useState } from 'react'
import type { WriteResult } from '../api/client.ts'
import { ApiError, createRecord } from '../api/client.ts'
import { daysBetween, nextCycleStart, planCycles } from './releaseDates.ts'
import { outcomeMessage } from './writeOutcome.ts'

/** More than this is a typo, not a plan - and each cycle is its own request (writes are single-entity, probe 29). */
const MAX_CYCLES = 20

type Outcome = { name: string; state: 'created' | 'unknown' | 'refused' | 'not sent'; detail?: string }

/**
 * ALM's "Multiple New Cycles" (Releases toolbar; gap list from the stock web-client survey): several back-to-back
 * cycles in one go. A preview lists every cycle with its dates and the release-window check before anything is sent.
 *
 * One POST per cycle, in order, and it STOPS at the first cycle that is not created: a refusal means the plan needs
 * changing, and an unknown outcome (an ALM 5xx) may have created that cycle - carrying on would build the rest of the
 * plan around a cycle nobody can see. What was sent, and what was not, is listed per cycle. Never retried from here.
 */
export function CycleBatch({
  project,
  releaseId,
  releaseStart,
  releaseEnd,
  cycleEnds,
  onAdded,
}: {
  project: string
  releaseId: string
  releaseStart: string
  releaseEnd: string
  /** The release's existing cycles' end dates: the plan starts the day after the latest. */
  cycleEnds: string[]
  onAdded: () => void
}) {
  const firstStart = nextCycleStart(cycleEnds, releaseStart)
  const [prefix, setPrefix] = useState('Cycle')
  const [count, setCount] = useState('3')
  const [start, setStart] = useState(firstStart)
  // Default: the rest of the release split three ways; two weeks when the release has no end date to split.
  const [days, setDays] = useState(() => {
    const left = daysBetween(firstStart, releaseEnd)
    return String(left > 0 ? Math.max(1, Math.floor(left / 3)) : 14)
  })
  const [running, setRunning] = useState(false)
  const [outcomes, setOutcomes] = useState<Outcome[] | null>(null)

  const n = Number(count)
  const d = Number(days)
  const plan = planCycles(prefix, n, start, d, releaseStart, releaseEnd)
  const misfit = plan.find((c) => c.problem)
  const problem =
    prefix.trim() === ''
      ? 'A name prefix is required.'
      : !Number.isInteger(n) || n < 1 || n > MAX_CYCLES
        ? `Between 1 and ${MAX_CYCLES} cycles.`
        : !Number.isInteger(d) || d < 1
          ? 'Each cycle lasts at least one day.'
          : plan.length === 0
            ? 'The start date must be in the form yyyy-mm-dd.'
            : misfit
              ? `${misfit.name}: ${misfit.problem}`
              : null

  async function create() {
    if (problem) return
    setRunning(true)
    const done: Outcome[] = plan.map((c) => ({ name: c.name, state: 'not sent' }))
    setOutcomes([...done])
    let wrote = false
    for (let i = 0; i < plan.length; i++) {
      const c = plan[i]
      let result: WriteResult
      try {
        result = await createRecord(project, 'release-cycles', {
          name: c.name,
          'parent-id': releaseId,
          'start-date': c.start,
          'end-date': c.end,
        })
      } catch (err) {
        done[i] = { name: c.name, state: 'refused', detail: err instanceof ApiError ? err.message : 'Not sent.' }
        break
      }
      if (result.kind === 'committed') {
        done[i] = { name: c.name, state: 'created' }
        wrote = true
        setOutcomes([...done])
        continue
      }
      const m = outcomeMessage(result)
      done[i] = { name: c.name, state: result.kind === 'unknown' ? 'unknown' : 'refused', detail: `${m.title}. ${m.body}` }
      wrote = wrote || result.kind === 'unknown'
      break
    }
    setOutcomes([...done])
    setRunning(false)
    if (wrote) onAdded()
  }

  const created = outcomes?.filter((o) => o.state === 'created').length ?? 0

  return (
    <details className="run-adder cycle-batch">
      <summary>New cycles…</summary>
      <div className="run-adder-search">
        <label className="run-muted">
          Name prefix <input value={prefix} onChange={(e) => setPrefix(e.target.value)} disabled={running} />
        </label>
        <label className="run-muted">
          How many{' '}
          <input type="number" min={1} max={MAX_CYCLES} value={count} onChange={(e) => setCount(e.target.value)}
                 disabled={running} />
        </label>
      </div>
      <div className="run-adder-search">
        <label className="run-muted">
          First starts <input type="date" value={start} onChange={(e) => setStart(e.target.value)} disabled={running} />
        </label>
        <label className="run-muted">
          Days each{' '}
          <input type="number" min={1} value={days} onChange={(e) => setDays(e.target.value)} disabled={running} />
        </label>
      </div>
      {plan.length > 0 && (
        <table className="run-table" aria-label="Cycles to create">
          <thead>
            <tr>
              <th scope="col">Cycle</th>
              <th scope="col">Start</th>
              <th scope="col">End</th>
              <th scope="col">{outcomes ? 'Result' : 'Fits the release'}</th>
            </tr>
          </thead>
          <tbody>
            {plan.map((c, i) => (
              <tr key={c.name}>
                <td>{c.name}</td>
                <td className="run-muted">{c.start}</td>
                <td className="run-muted">{c.end}</td>
                <td className="run-muted">
                  {outcomes ? describe(outcomes[i]) : c.problem ? `No — ${c.problem}` : 'Yes'}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {problem && (
        <p className="run-note run-note-warning" role="status">
          {problem}
        </p>
      )}
      {outcomes && !running && (
        <p className="run-note" role="status">
          Created {created} of {plan.length}.{' '}
          {outcomes.find((o) => o.state === 'unknown' || o.state === 'refused')?.detail ?? ''}
        </p>
      )}
      <div className="run-adder-search">
        <button type="button" className="btn btn-primary" disabled={running || problem !== null || outcomes !== null}
                onClick={() => void create()}>
          {running ? 'Creating…' : plan.length === 1 ? 'Create 1 cycle' : `Create ${plan.length} cycles`}
        </button>
        {outcomes && !running && (
          <button
            type="button"
            className="btn"
            onClick={() => {
              setOutcomes(null)
              // The release has just grown: the next plan starts after what was created.
              setStart(nextCycleStart(cycleEnds, releaseStart))
            }}
          >
            Plan more
          </button>
        )}
      </div>
    </details>
  )
}

function describe(o: Outcome | undefined): string {
  switch (o?.state) {
    case 'created':
      return 'Created'
    case 'unknown':
      return 'ALM answered with an error — it may exist; check before creating it again'
    case 'refused':
      return 'Refused'
    default:
      return 'Not sent'
  }
}
