import { useCallback, useEffect, useState } from 'react'
import type { Health } from '../api/client.ts'
import { ApiError, fetchHealth } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { plural, upstreamLines } from './health.ts'
import { KeyChange } from './KeyChange.tsx'

type Tone = 'ok' | 'warn' | 'bad' | 'off'

const BADGE: Record<Tone, string> = { ok: 'badge-yes', warn: 'badge-ro', bad: 'badge-error', off: '' }
const WORD: Record<Tone, string> = { ok: 'OK', warn: 'Check', bad: 'Down', off: 'Off' }

const LAST_KIND: Record<NonNullable<Health['upstream']['lastKind']>, string> = {
  READ_5XX: 'a server error on a read',
  READ_FAILED: 'a read that failed every retry',
  SESSION_DROPPED: 'an expired session',
  WRITE_UNKNOWN: 'a write with an unknown outcome',
}

const RUN_STATE: Record<NonNullable<Health['runs'][number]['state']>, string> = {
  RUNNING: 'running',
  HALTED: 'stopped on a problem',
  FINISHED: 'finished',
  INTERRUPTED: 'interrupted',
}

function SidecarLine({ s }: { s: Health['sidecar'] }) {
  if (!s.configured) return <span className="home-muted">Not set up on this server - its panels say so where used.</span>
  if (!s.reachable) return <span>Set up, but not answering. The OTA panels will fail until it is restarted.</span>
  return (
    <span>
      Running{s.bits ? ` (${s.bits}-bit)` : ''}
      {s.otaRegistered === false ? ' - but ALM’s desktop client is not registered, so it cannot reach ALM.' : '.'}
    </span>
  )
}

function sidecarTone(s: Health['sidecar']): Tone {
  if (!s.configured) return 'off'
  if (!s.reachable || s.otaRegistered === false) return 'bad'
  return 'ok'
}

/**
 * Connection health (P7b #6): whether ALM answers this project with the server's key, how many sessions are open, what
 * ALM has answered badly in the last hour, whether the Windows add-on is up, and the record generator's latest runs.
 * One small read, so it loads on open.
 */
export function HealthCard({ project }: { project: string }) {
  const [busy, setBusy] = useState(true)
  const [error, setError] = useState<string | null>(null)
  const [health, setHealth] = useState<Health | null>(null)

  const load = useCallback(async () => {
    setBusy(true)
    setError(null)
    try {
      setHealth(await fetchHealth(project))
    } catch (err) {
      setError(err instanceof ApiError ? (err.detail ?? err.message) : 'The server could not be asked.')
    } finally {
      setBusy(false)
    }
  }, [project])

  useEffect(() => {
    void load()
  }, [load])

  const lines = health ? upstreamLines(health.upstream) : []
  const errorTone: Tone = !health ? 'off' : health.upstream.writeUnknown + health.upstream.readFailed > 0 ? 'bad' : lines.length > 0 ? 'warn' : 'ok'

  return (
    <section className="home-card" aria-labelledby="health-title" aria-busy={busy}>
      <div className="home-card-head">
        <h3 id="health-title">
          Connection health{' '}
          <InfoTip label="Connection health">
            Checked by this Alt-ALM server, for the project in the header. <b>ALM</b>: one small read with the server’s
            API key - it proves the key, a session and the project at once. <b>Sessions</b>: the server shares a small
            pool of ALM sessions between everyone using it. <b>ALM errors</b> count since the server last started, for
            the last hour. A write with an unknown outcome is one ALM answered with a server error; it may still have
            saved, so check before repeating it.
          </InfoTip>
        </h3>
        <div className="home-card-actions">
          <button type="button" className="btn" onClick={() => void load()} disabled={busy}>
            {busy ? 'Checking…' : 'Check again'}
          </button>
        </div>
      </div>

      {error && (
        <p className="home-note home-note-error" role="alert">
          {error}
        </p>
      )}

      {health && (
        <dl className="home-health">
          <dt>ALM</dt>
          <dd>
            <span className={`badge ${BADGE[health.alm.ok ? 'ok' : 'bad']}`}>{WORD[health.alm.ok ? 'ok' : 'bad']}</span>
            {health.alm.ok ? (
              <span>
                Answering for this project, in {health.alm.millis.toLocaleString()} ms.
              </span>
            ) : (
              <span>Not answering for this project. {health.alm.problem}</span>
            )}
          </dd>

          <dt>Sessions</dt>
          <dd>
            {health.pool.live >= health.pool.max && health.pool.idle === 0 ? (
              <>
                <span className={`badge ${BADGE.warn}`}>Busy</span>
                <span>
                  All {health.pool.max.toLocaleString()} in use; further requests wait for one to free up. Normal for a
                  moment after this page opens, since it reads every project at once.
                </span>
              </>
            ) : (
              <>
                <span className={`badge ${BADGE.ok}`}>{WORD.ok}</span>
                <span>
                  {plural(health.pool.live, 'open', 'open')}, {health.pool.idle.toLocaleString()} idle, at most{' '}
                  {health.pool.max.toLocaleString()}.
                </span>
              </>
            )}
          </dd>

          <dt>ALM errors</dt>
          <dd>
            <span className={`badge ${BADGE[errorTone]}`}>{WORD[errorTone]}</span>
            {lines.length === 0 ? (
              <span>None in the last {health.upstream.windowMinutes} minutes.</span>
            ) : (
              <span>
                In the last {health.upstream.windowMinutes} minutes: {lines.join('; ')}.
              </span>
            )}
            {health.upstream.last && health.upstream.lastKind && (
              <span className="home-muted">
                {' '}
                Latest: {LAST_KIND[health.upstream.lastKind]}
                {health.upstream.lastStatus > 0 ? ` (HTTP ${health.upstream.lastStatus})` : ''} at{' '}
                {new Date(health.upstream.last).toLocaleString()}.
              </span>
            )}
          </dd>

          <dt>Windows add-on</dt>
          <dd>
            <span className={`badge ${BADGE[sidecarTone(health.sidecar)]}`}>{WORD[sidecarTone(health.sidecar)]}</span>
            <SidecarLine s={health.sidecar} />
          </dd>

          <dt>Generator runs</dt>
          <dd>
            {health.runsProblem ? (
              <span>{health.runsProblem}</span>
            ) : health.runs.length === 0 ? (
              <span className="home-muted">No runs on this server yet.</span>
            ) : (
              <ul className="home-runs">
                {health.runs.map((r) => (
                  <li key={r.runId}>
                    <code>{r.runId}</code>{' '}
                    <span className="home-muted">{r.thisProject ? 'this project' : 'another project'}</span>
                    {' · '}
                    {r.state ? RUN_STATE[r.state] : 'state unknown'}, {r.done.toLocaleString()} of{' '}
                    {plural(r.total, 'row', 'rows')}
                    {r.startedAt && <span className="home-muted"> · {new Date(r.startedAt).toLocaleString()}</span>}
                  </li>
                ))}
              </ul>
            )}
          </dd>
        </dl>
      )}
      {health && (
        <p className="home-foot home-muted">Checked {new Date(health.checkedAt).toLocaleTimeString()}.</p>
      )}
      {/* P7c: after a rotation the card re-checks, which is the proof the new key reads this project. */}
      <KeyChange onRotated={() => void load()} />
    </section>
  )
}
