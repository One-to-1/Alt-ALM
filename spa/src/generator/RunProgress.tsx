import { useState } from 'react'
import type { CleanupMode, CleanupResponse, Project, RunProgress as Progress } from '../api/client.ts'
import { ApiError, cleanupGeneration, resumeGeneration } from '../api/client.ts'

interface Props {
  project: Project
  runId: string
  progress: Progress | null
  pollError: string | null
  /** Called after a resume is accepted, so polling starts again. */
  onResumed: () => void
}

const STATE_TEXT: Record<Progress['state'], string> = {
  RUNNING: 'Running',
  FINISHED: 'Finished',
  HALTED: 'Stopped — some rows may be written',
  INTERRUPTED: 'Interrupted — some rows may be written',
}

/**
 * One run's progress, and what can be done about it.
 *
 * ⚠️ **A stopped run offers Resume and Clean up — never Retry.** A halted row may have committed:
 * ALM answers a 5xx that sometimes stored the row (probe 4). Resume finds each unsettled row before
 * it sends anything again, which is what makes it safe; a "Retry" that re-sent the plan would make
 * duplicates of exactly the rows that worked. So the stopped states share the app's `unknown` tone
 * (writeOutcome), not the error tone.
 */
export function RunProgressView({ project, runId, progress, pollError, onResumed }: Props) {
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState<string | null>(null)
  const [cleanupMode, setCleanupMode] = useState<CleanupMode>('REPLAY')
  const [cleanup, setCleanup] = useState<CleanupResponse | null>(null)

  const state = progress?.state ?? null
  const stopped = state === 'HALTED' || state === 'INTERRUPTED'
  const terminal = state !== null && state !== 'RUNNING'
  const tone = state === 'FINISHED' ? 'ok' : stopped ? 'unknown' : 'busy'

  async function act(work: () => Promise<void>) {
    setBusy(true)
    setActionError(null)
    try {
      await work()
    } catch (err: unknown) {
      setActionError(err instanceof ApiError || err instanceof Error ? err.message : 'The request failed.')
    } finally {
      setBusy(false)
    }
  }

  const resume = () =>
    act(async () => {
      await resumeGeneration(project, runId)
      setCleanup(null)
      onResumed()
    })

  const previewCleanup = () =>
    act(async () => {
      setCleanup(await cleanupGeneration(project, runId, cleanupMode, false))
    })

  const executeCleanup = () =>
    act(async () => {
      if (!cleanup) return
      setCleanup(await cleanupGeneration(project, runId, cleanup.source === 'SWEEP' ? 'SWEEP' : 'REPLAY', true, cleanup.digest))
    })

  const pct = progress && progress.total > 0 ? Math.round((100 * progress.done) / progress.total) : 0

  return (
    <section className={`gen-run tone-${tone}`} aria-label={`Run ${runId}`}>
      <h3>
        Run <code>{runId}</code>
      </h3>

      {/* One live region for the run's state, so a screen reader hears RUNNING → FINISHED once each. */}
      <p className="gen-run-state" role="status">
        {progress ? (
          <>
            <strong>{STATE_TEXT[progress.state]}</strong> · {progress.done} of {progress.total} rows
            {progress.state === 'RUNNING' && progress.currentKey ? ` · writing ${progress.currentKey}` : ''}
          </>
        ) : (
          'Reading the run status…'
        )}
      </p>

      {progress && (
        <progress className="gen-progress" max={progress.total || 1} value={progress.done} aria-label="Rows written">
          {pct}%
        </progress>
      )}

      {pollError && (
        <p className="gen-note">
          Could not read the status ({pollError}). The run carries on regardless; trying again.
        </p>
      )}

      {progress?.halt && (
        <div className="gen-halt">
          <p>
            Stopped at <code>{progress.halt.key}</code>
            {progress.halt.kind ? ` (${progress.halt.kind})` : ''}
            {progress.halt.errorId ? ` — ${progress.halt.errorId}` : ''}
          </p>
          {progress.halt.detail && <p className="gen-halt-detail">{progress.halt.detail}</p>}
          <p className="gen-note">
            Resume checks whether each unfinished row was written before it sends it again.
          </p>
        </div>
      )}

      {progress && progress.throughput.rows > 0 && (
        <p className="gen-meta">
          {Math.round(progress.throughput.rowsPerMinute)} rows/min · p50 {progress.throughput.p50Ms} ms · p95{' '}
          {progress.throughput.p95Ms} ms
          {progress.throughput.verifiedUnknown > 0 &&
            ` · ${progress.throughput.verifiedUnknown} answered 5xx and were confirmed by re-reading`}
        </p>
      )}

      <div className="gen-actions">
        {stopped && (
          <button type="button" className="btn" onClick={resume} disabled={busy}>
            Resume
          </button>
        )}
        {terminal && (
          <>
            <label className="gen-inline">
              <span className="sr-only">Cleanup mode</span>
              <select
                className="field"
                value={cleanupMode}
                onChange={(e) => {
                  setCleanupMode(e.target.value as CleanupMode)
                  setCleanup(null)
                }}
                disabled={busy}
              >
                <option value="REPLAY">Replay the run's log</option>
                <option value="SWEEP">Sweep by run name</option>
              </select>
            </label>
            <button type="button" className="btn" onClick={previewCleanup} disabled={busy}>
              Clean up this run…
            </button>
          </>
        )}
      </div>

      {actionError && (
        <p className="gen-error" role="alert">
          {actionError}
        </p>
      )}

      {cleanup && <CleanupView cleanup={cleanup} busy={busy} onExecute={executeCleanup} />}
    </section>
  )
}

function CleanupView({
  cleanup,
  busy,
  onExecute,
}: {
  cleanup: CleanupResponse
  busy: boolean
  onExecute: () => void
}) {
  const result = cleanup.result
  return (
    <div className="gen-cleanup">
      {result ? (
        <p role="status">
          {result.complete ? <strong>Cleaned up.</strong> : <strong>Cleanup stopped.</strong>} {result.deleted}{' '}
          deleted, {result.alreadyAbsent} already gone
          {result.stoppedAt ? ` — stopped at ${result.stoppedAt}` : ''}.
        </p>
      ) : cleanup.toDelete === 0 ? (
        <p role="status">
          Nothing of run <code>{cleanup.runId}</code> is left to delete
          {cleanup.items.length > 0 ? ` (${cleanup.items.length} already gone)` : ''}.
        </p>
      ) : (
        <>
          <p>
            {cleanup.toDelete} row{cleanup.toDelete === 1 ? '' : 's'} of run <code>{cleanup.runId}</code> would be
            deleted ({cleanup.items.length - cleanup.toDelete} already gone). Nothing has been deleted yet.
          </p>
          <button
            type="button"
            className="btn"
            onClick={onExecute}
            disabled={busy || cleanup.items.length === 0}
          >
            Delete {cleanup.toDelete} row{cleanup.toDelete === 1 ? '' : 's'}
          </button>
        </>
      )}
      {cleanup.refused.length > 0 && (
        <details className="gen-unverified" open>
          <summary>{cleanup.refused.length} row(s) left in place — not provably this run's</summary>
          <ul>
            {cleanup.refused.map((r, i) => (
              <li key={i}>{r}</li>
            ))}
          </ul>
        </details>
      )}
    </div>
  )
}
