import { useEffect, useState } from 'react'
import type { RunProgress } from '../api/client.ts'
import { fetchGenerationRun } from '../api/client.ts'

/** How often a running run is asked about. One row takes ~0.4 s (S3–S7 live runs), so 1 s is plenty. */
export const POLL_MS = 1000
/** The longest wait between polls after repeated network failures. */
export const MAX_BACKOFF_MS = 15000

/**
 * The live state of one generator run.
 *
 * Polls every {@link POLL_MS} while the run is RUNNING and stops on any terminal state (FINISHED,
 * HALTED, INTERRUPTED) or on unmount. A failed poll is not an answer about the run — the run carries
 * on server-side whatever the browser's connection does — so it keeps the last known progress and
 * retries with a doubling backoff rather than showing the run as failed.
 *
 * @param runId   null for "no run": nothing is fetched
 * @param restart bump to poll again after a resume, which puts a terminal run back to RUNNING
 * @returns the latest progress, and the last poll error (null once a poll succeeds)
 */
export function useRunPolling(
  runId: string | null,
  restart = 0,
): { progress: RunProgress | null; pollError: string | null } {
  const [progress, setProgress] = useState<RunProgress | null>(null)
  const [pollError, setPollError] = useState<string | null>(null)

  useEffect(() => {
    if (!runId) {
      setProgress(null)
      return
    }
    let cancelled = false
    let timer: ReturnType<typeof setTimeout> | undefined
    let failures = 0

    const poll = () => {
      fetchGenerationRun(runId)
        .then((p) => {
          if (cancelled) return
          failures = 0
          setPollError(null)
          setProgress(p)
          if (p.state === 'RUNNING') timer = setTimeout(poll, POLL_MS)
        })
        .catch((err: unknown) => {
          if (cancelled) return
          failures++
          setPollError(err instanceof Error ? err.message : 'Could not read the run status.')
          timer = setTimeout(poll, Math.min(MAX_BACKOFF_MS, POLL_MS * 2 ** failures))
        })
    }
    poll()
    return () => {
      cancelled = true
      if (timer !== undefined) clearTimeout(timer)
    }
  }, [runId, restart])

  return { progress, pollError }
}
