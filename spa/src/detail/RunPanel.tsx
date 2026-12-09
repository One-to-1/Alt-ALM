import { useCallback, useEffect, useRef, useState } from 'react'
import type { Choice, GridRow, WriteResult } from '../api/client.ts'
import { ApiError, fetchChoices, fetchGrid, startRun, updateRecord } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { memoToLines, plainTextToMemo } from './richText.ts'
import { outcomeMessage } from './writeOutcome.ts'
import { StatusBadge } from './StatusBadge.tsx'
import { firstOpenStep, resultKeys } from './runnerKeys.ts'
import './RunPanel.css'

/**
 * Manual test execution (P3, #72/#87-#90): run a test instance step by step.
 *
 * Shaped by probe 49, and the shape is the point:
 * - **Start run** writes the instance's status ONCE (`Not Completed`), which makes ALM synthesize a run with its
 *   steps copied from the design steps. Every such write creates another run, so nothing else here writes the
 *   instance.
 * - Each step's result is a write to that step; it does not move the run's status.
 * - The run's verdict is a write to the RUN. On the latest run the instance follows it, so the Test Lab grid
 *   shows the verdict — without a second run being created.
 *
 * On a test instance it works on the instance's latest run; on a run, on that run (continuing a run, #74/#90).
 *
 * Keyboard (gap list, matrix #93): the steps are one roving tab stop. On a step, ↑/↓ (or K/J) move, Home/End jump,
 * P/F/B/N record Passed/Failed/Blocked/N/A - when the project's list has that status - and move to the next step,
 * and A or Enter goes to the step's actual result. Keys typed inside the result box or a dropdown are theirs, except
 * ALM's own chords Ctrl+Alt+P / Ctrl+Alt+F, which work from anywhere in the step.
 */
export function RunPanel({
  project,
  collection,
  entityId,
  writable,
  onChanged,
}: {
  project: string
  collection: 'test-instances' | 'runs'
  entityId: string
  writable: boolean
  onChanged: () => void
}) {
  const [run, setRun] = useState<GridRow | null>(null)
  const [steps, setSteps] = useState<GridRow[]>([])
  const [statuses, setStatuses] = useState<{ step: Choice[]; run: Choice[] }>({ step: [], run: [] })
  const [phase, setPhase] = useState<'loading' | 'ready' | 'error'>('loading')
  const [busy, setBusy] = useState<string | null>(null)
  const [message, setMessage] = useState<{ tone: string; text: string } | null>(null)
  /** The step that holds the roving tab stop. */
  const [current, setCurrent] = useState(0)
  const stepRefs = useRef<(HTMLLIElement | null)[]>([])
  const placed = useRef<string | null>(null)

  const load = useCallback(async () => {
    setPhase('loading')
    try {
      const runs = await fetchGrid({
        collection: 'runs',
        project,
        pageSize: 1,
        start: 1,
        sort: 'id',
        desc: true,
        filters: collection === 'runs' ? { id: entityId } : { 'testcycl-id': entityId },
      })
      const current = runs.rows[0] ?? null
      setRun(current)
      if (current) {
        const s = await fetchGrid({
          collection: 'run-steps',
          project,
          pageSize: 500,
          start: 1,
          sort: 'step-order',
          filters: { 'parent-id': current.id },
        })
        setSteps(s.rows)
        // Start at the first step without a result - once per run, not on every reload after a write.
        if (placed.current !== current.id) {
          placed.current = current.id
          setCurrent(firstOpenStep(s.rows.map((r) => one(r, 'status'))))
        }
      } else {
        setSteps([])
      }
      const [stepChoices, runChoices] = await Promise.all([
        fetchChoices(project, 'run-steps'),
        fetchChoices(project, 'runs'),
      ])
      setStatuses({ step: stepChoices['status'] ?? [], run: runChoices['status'] ?? [] })
      setPhase('ready')
    } catch {
      setPhase('error')
    }
  }, [project, collection, entityId])

  useEffect(() => {
    void load()
  }, [load])

  function report(result: WriteResult, success: string) {
    if (result.kind === 'committed') {
      setMessage({ tone: 'success', text: success })
    } else {
      const m = outcomeMessage(result)
      setMessage({ tone: m.tone, text: `${m.title}. ${m.body}` })
    }
  }

  /** True when the write committed - the keyboard runner moves on only then. */
  async function write(key: string, action: () => Promise<WriteResult>, success: string): Promise<boolean> {
    setBusy(key)
    setMessage(null)
    let committed = false
    try {
      const result = await action()
      report(result, success)
      committed = result.kind === 'committed'
      if (committed || result.kind === 'unknown') {
        await load()
        onChanged()
      }
    } catch (err) {
      setMessage({ tone: 'error', text: err instanceof ApiError ? err.message : 'The write did not go through.' })
    }
    setBusy(null)
    return committed
  }

  const keys = writable ? resultKeys(statuses.step) : []

  function focusStep(i: number) {
    const next = Math.max(0, Math.min(steps.length - 1, i))
    setCurrent(next)
    stepRefs.current[next]?.focus()
  }

  function onStepKey(e: React.KeyboardEvent<HTMLLIElement>, i: number, step: GridRow) {
    const k = e.key.length === 1 ? e.key.toLowerCase() : e.key
    // ALM's own runner keys (stock web-client survey, 2026-12-04): Ctrl+Alt+P passes, Ctrl+Alt+F fails - from anywhere
    // in the step, the result box included, since a chord types nothing. `code` too: Ctrl+Alt is AltGr on some
    // layouts, where `key` is the AltGr character rather than the letter.
    const chord = e.ctrlKey && e.altKey && !e.metaKey && (e.code === 'KeyP' || e.code === 'KeyF')
    // Otherwise keys typed in the result box, the status dropdown or a button belong to them.
    if (!chord && (e.target !== e.currentTarget || e.ctrlKey || e.metaKey || e.altKey)) return
    if (chord) {
      const hit = busy === null ? keys.find((x) => x.key === (e.code === 'KeyP' ? 'p' : 'f')) : undefined
      if (hit) {
        const status = hit.choice.value
        void write(`s${step.id}`, () => updateRecord(project, 'run-steps', step.id, { status }),
          `${one(step, 'name')}: ${status}.`).then((ok) => focusStep(ok ? i + 1 : i))
      }
      e.preventDefault()
      return
    }
    if (k === 'ArrowDown' || k === 'j') focusStep(i + 1)
    else if (k === 'ArrowUp' || k === 'k') focusStep(i - 1)
    else if (k === 'Home') focusStep(0)
    else if (k === 'End') focusStep(steps.length - 1)
    else if ((k === 'a' || k === 'Enter') && writable) e.currentTarget.querySelector('textarea')?.focus()
    else {
      const hit = busy === null ? keys.find((x) => x.key === k) : undefined
      if (!hit) return
      const status = hit.choice.value
      void write(`s${step.id}`, () => updateRecord(project, 'run-steps', step.id, { status }),
        `${one(step, 'name')}: ${status}.`).then((ok) => focusStep(ok ? i + 1 : i))
    }
    e.preventDefault()
  }

  const runStatus = one(run, 'status')
  const done = steps.filter((s) => !['No Run', ''].includes(one(s, 'status'))).length

  return (
    <div className="run-panel">
      <div className="run-head">
        <h4>
          {collection === 'runs' ? 'Run steps' : 'Test run'}{' '}
          <InfoTip label="test runs">
            Start run creates a new run in ALM with this test’s steps, each “No Run”. Record each step’s result,
            then set the run’s status — on the latest run, the test instance takes that status too. ALM names the
            run itself, and every start creates another run, so finish one before starting the next.
          </InfoTip>
        </h4>
        {collection === 'test-instances' && writable && (
          <button
            type="button"
            className="btn btn-primary"
            disabled={busy !== null || phase === 'loading'}
            onClick={() => void write('start', () => startRun(project, entityId), 'Run started.')}
          >
            {busy === 'start' ? 'Starting…' : run ? 'Start new run' : 'Start run'}
          </button>
        )}
      </div>

      {message && (
        <p className={`run-note run-note-${message.tone}`} role="status">
          {message.text}
        </p>
      )}

      {phase === 'loading' && <p className="run-note">Loading…</p>}
      {phase === 'error' && (
        <p className="run-note run-note-error" role="alert">
          Could not load the run.
        </p>
      )}

      {phase === 'ready' && !run && (
        <p className="run-note">This test instance has not been run yet.</p>
      )}

      {phase === 'ready' && run && (
        <>
          <div className="run-summary">
            <span className="run-name">{one(run, 'name')}</span>
            <StatusBadge status={runStatus} />
            <span className="run-progress">
              {done} of {steps.length} {steps.length === 1 ? 'step' : 'steps'} recorded
            </span>
            {writable && statuses.run.length > 0 && (
              <label className="run-verdict">
                Run status
                <select
                  value={runStatus}
                  disabled={busy !== null}
                  onChange={(e) => {
                    const status = e.target.value
                    void write('run', () => updateRecord(project, 'runs', run.id, { status }), `Run set to ${status}.`)
                  }}
                >
                  {statuses.run.map((c) => (
                    <option key={c.value} value={c.value}>
                      {c.label}
                    </option>
                  ))}
                </select>
              </label>
            )}
          </div>

          {steps.length === 0 ? (
            <p className="run-note">This run has no steps — its test had no design steps when the run started.</p>
          ) : (
            <>
            <p className="run-keys" id="run-keys">
              On a step: <kbd>↑</kbd> <kbd>↓</kbd> move
              {keys.map((x) => (
                <span key={x.key}>
                  {' · '}
                  <kbd>{x.key.toUpperCase()}</kbd> {x.choice.label}
                </span>
              ))}
              {writable && (
                <>
                  {' · '}
                  <kbd>A</kbd> actual result
                </>
              )}
            </p>
            <ol className="run-steps" aria-describedby="run-keys">
              {steps.map((s, i) => (
                <RunStep
                  key={s.id}
                  itemRef={(el) => {
                    stepRefs.current[i] = el
                  }}
                  isCurrent={i === Math.min(current, steps.length - 1)}
                  onFocus={() => setCurrent(i)}
                  onKeyDown={(e) => onStepKey(e, i, s)}
                  step={s}
                  choices={statuses.step}
                  writable={writable}
                  busy={busy !== null}
                  onStatus={(status) =>
                    void write(`s${s.id}`, () => updateRecord(project, 'run-steps', s.id, { status }),
                      `${one(s, 'name')}: ${status}.`)
                  }
                  onActual={(text) =>
                    void write(`a${s.id}`, () =>
                      updateRecord(project, 'run-steps', s.id, { actual: plainTextToMemo(text) }),
                      `${one(s, 'name')}: actual result saved.`)
                  }
                />
              ))}
            </ol>
            </>
          )}
        </>
      )}
    </div>
  )
}

function RunStep({
  itemRef,
  isCurrent,
  onFocus,
  onKeyDown,
  step,
  choices,
  writable,
  busy,
  onStatus,
  onActual,
}: {
  itemRef: (el: HTMLLIElement | null) => void
  isCurrent: boolean
  onFocus: () => void
  onKeyDown: (e: React.KeyboardEvent<HTMLLIElement>) => void
  step: GridRow
  choices: Choice[]
  writable: boolean
  busy: boolean
  onStatus: (status: string) => void
  onActual: (text: string) => void
}) {
  const stored = memoToLines(one(step, 'actual'))
  const [actual, setActual] = useState(stored)
  useEffect(() => setActual(stored), [stored])
  const description = memoToLines(one(step, 'description'))
  const expected = memoToLines(one(step, 'expected'))
  const status = one(step, 'status')

  return (
    <li
      ref={itemRef}
      className={`run-step${isCurrent ? ' is-current' : ''}`}
      tabIndex={isCurrent ? 0 : -1}
      aria-label={`${one(step, 'name')}: ${status || 'No Run'}`}
      onFocus={(e) => {
        if (e.target === e.currentTarget) onFocus()
      }}
      onKeyDown={onKeyDown}
    >
      <div className="run-step-head">
        <span className="run-step-name">{one(step, 'name')}</span>
        {writable && choices.length > 0 ? (
          <select
            aria-label={`Status of ${one(step, 'name')}`}
            value={status}
            disabled={busy}
            onChange={(e) => onStatus(e.target.value)}
          >
            {choices.map((c) => (
              <option key={c.value} value={c.value}>
                {c.label}
              </option>
            ))}
          </select>
        ) : (
          <StatusBadge status={status} />
        )}
      </div>
      <dl className="run-step-body">
        <dt>Description</dt>
        <dd>{description || '—'}</dd>
        <dt>Expected</dt>
        <dd>{expected || '—'}</dd>
        <dt>Actual</dt>
        <dd>
          {writable ? (
            <div className="run-step-actual">
              <textarea
                aria-label={`Actual result of ${one(step, 'name')}`}
                value={actual}
                rows={2}
                disabled={busy}
                onChange={(e) => setActual(e.target.value)}
              />
              {actual !== stored && (
                <button type="button" className="btn" disabled={busy} onClick={() => onActual(actual)}>
                  Save
                </button>
              )}
            </div>
          ) : (
            stored || '—'
          )}
        </dd>
      </dl>
    </li>
  )
}

function one(row: GridRow | null, field: string): string {
  return row?.values[field]?.[0] ?? ''
}
