import { useEffect, useState } from 'react'
import type { GeneratorConfig, PreviewResponse, Project } from '../api/client.ts'
import { ApiError, fetchGeneratorConfig, previewGeneration, startGeneration } from '../api/client.ts'
import { PlanForm } from './PlanForm.tsx'
import { DEFAULT_DRAFT, toPlan, type PlanDraft } from './plan.ts'
import { PreviewView } from './PreviewView.tsx'
import { RunProgressView } from './RunProgress.tsx'
import { useRunPolling } from './useRunPolling.ts'
import './GeneratorPanel.css'
import { InfoTip } from '../shell/InfoTip.tsx'

/**
 * The record generator: author a plan, preview it, run exactly what was previewed, watch it, and
 * resume or clean it up (P4a S8).
 *
 * <h2>Run is shown only when three things hold</h2>
 * <ol>
 *   <li>the server says this project is <strong>executable</strong> — its own allowlist and execute
 *       switch, from {@code /api/generator/config}. ⚠️ Never {@code Project.writable}: enrolment
 *       makes every project writable, and the generator's gates are separate and stricter;</li>
 *   <li>a preview exists <strong>for the form as it is now</strong> — any edit discards it, because
 *       the run executes the previewed plan by digest and an edited form is a different plan;</li>
 *   <li>that preview has <strong>no problems</strong>.</li>
 * </ol>
 * The server enforces all of it again (the digest check, the gate); hiding the button is so nobody is
 * offered an action that would only be refused.
 */
export function GeneratorPanel({ project }: { project: Project }) {
  const [config, setConfig] = useState<GeneratorConfig | null>(null)
  const [configError, setConfigError] = useState<string | null>(null)
  const [draft, setDraft] = useState<PlanDraft>(DEFAULT_DRAFT)
  const [previewed, setPreviewed] = useState<PreviewResponse | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [runId, setRunId] = useState<string | null>(null)
  const [restart, setRestart] = useState(0)
  const [openRunId, setOpenRunId] = useState('')
  const { progress, pollError } = useRunPolling(runId, restart)

  useEffect(() => {
    let cancelled = false
    fetchGeneratorConfig(project)
      .then((c) => {
        if (!cancelled) setConfig(c)
      })
      .catch((err: unknown) => {
        if (!cancelled) setConfigError(err instanceof Error ? err.message : 'Could not read the generator configuration.')
      })
    return () => {
      cancelled = true
    }
  }, [project])

  function edit(next: PlanDraft) {
    setDraft(next)
    // The preview described the old form. Keeping it would put a Run button under a plan that is
    // not the one it would run.
    setPreviewed(null)
    setError(null)
  }

  async function preview() {
    setBusy(true)
    setError(null)
    try {
      setPreviewed(await previewGeneration(toPlan(project, draft)))
    } catch (err: unknown) {
      setPreviewed(null)
      setError(err instanceof Error ? err.message : 'The preview failed.')
    } finally {
      setBusy(false)
    }
  }

  async function run() {
    if (!previewed) return
    setBusy(true)
    setError(null)
    try {
      // The stamped plan exactly as the server echoed it, with the preview's run id and digest.
      const accepted = await startGeneration(previewed.plan, previewed.preview.runId, previewed.preview.digest)
      setRunId(accepted.runId)
    } catch (err: unknown) {
      setError(
        err instanceof ApiError && err.code === 'PLAN_CHANGED'
          ? 'The project or plan changed since this preview. Preview again before running.'
          : err instanceof Error
            ? err.message
            : 'The run could not be started.',
      )
    } finally {
      setBusy(false)
    }
  }

  const running = progress?.state === 'RUNNING' || (runId !== null && progress === null)
  const canRun =
    config?.executable === true &&
    previewed !== null &&
    previewed.preview.problems.length === 0 &&
    runId === null

  return (
    <div className="gen-panel">
      <header className="gen-header">
        <h2>
          Record Generator{' '}
          <InfoTip label="the Record Generator">
            Fills a project with realistic dummy records for testing: requirements, tests, defects, releases and the
            links between them. Preview shows exactly what would be created and writes nothing. Every record it
            creates is named with the run’s prefix, so Cleanup can find and remove that run’s records later.
          </InfoTip>
        </h2>
        {config && (
          <p className="gen-target">
            Target: <strong>{config.target.project}</strong> <span className="gen-dim">({config.target.domain})</span>
            {config.target.sandbox ? (
              <span className="gen-badge tone-ok">sandbox</span>
            ) : (
              <span className="gen-badge tone-unknown">not the sandbox</span>
            )}
            <span className="gen-dim">
              {' '}
              · names start <code>{config.prefix}-</code> · at most {config.maxRowsPerRun} rows per run
            </span>
          </p>
        )}
      </header>

      {configError && (
        <p className="gen-error" role="alert">
          {configError}
        </p>
      )}

      {config && !config.plannable && (
        <div className="gen-refusal" role="alert">
          <strong>The generator cannot be used on this project.</strong>
          {config.refusal && (
            <p>
              <code>{config.refusal.code}</code> {config.refusal.detail}
            </p>
          )}
        </div>
      )}

      {config?.plannable && (
        <>
          {!config.executable && (
            <div className="gen-refusal">
              <strong>Preview only — runs are switched off for this project.</strong>
              {config.refusal && (
                <p>
                  <code>{config.refusal.code}</code> {config.refusal.detail}
                </p>
              )}
            </div>
          )}

          <PlanForm draft={draft} onChange={edit} disabled={busy || running} />

          <div className="gen-actions">
            <button type="button" className="btn" onClick={preview} disabled={busy || running}>
              Preview
            </button>
            {canRun && previewed && (
              <button type="button" className="btn gen-run-btn" onClick={run} disabled={busy}>
                Run {Object.values(previewed.preview.counts).reduce((a, b) => a + b, 0)} rows into{' '}
                {config.target.project}
              </button>
            )}
          </div>

          {error && (
            <p className="gen-error" role="alert">
              {error}
            </p>
          )}

          {previewed && <PreviewView preview={previewed.preview} />}
        </>
      )}

      {runId && (
        <RunProgressView
          project={project}
          runId={runId}
          progress={progress}
          pollError={pollError}
          onResumed={() => setRestart((n) => n + 1)}
        />
      )}

      {config?.plannable && runId === null && (
        <form
          className="gen-open"
          onSubmit={(e) => {
            e.preventDefault()
            const id = openRunId.trim().toLowerCase()
            if (/^[0-9a-f]{6}$/.test(id)) setRunId(id)
          }}
        >
          <label className="gen-inline">
            <span>Open an earlier run (to resume or clean it up)</span>
            <input
              className="field"
              value={openRunId}
              placeholder="run id, e.g. 6757b4"
              onChange={(e) => setOpenRunId(e.target.value)}
            />
          </label>
          <button type="submit" className="btn" disabled={!/^[0-9a-fA-F]{6}$/.test(openRunId.trim())}>
            Open
          </button>
        </form>
      )}
    </div>
  )
}
