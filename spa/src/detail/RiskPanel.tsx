import { useEffect, useState, type ReactNode } from 'react'
import type { Choice, FieldValue, RiskAnalysis, RiskApplied, RiskKind, WriteResult } from '../api/client.ts'
import {
  ApiError,
  applyRiskAnalysis,
  fetchChoices,
  fetchRiskAnalysis,
  refreshRiskPolicy,
  fetchRiskKinds,
  updateRecord,
} from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { RiskHeatGrid } from './RiskHeatGrid.tsx'
import { outcomeMessage } from './writeOutcome.ts'
import './RiskPanel.css'

/**
 * The requirement's Risk Analysis tab (#17-19), shaped by the requirement type's part in risk analysis:
 *
 * - **assessment** (Functional, Business, …): its Business Criticality, Failure Probability, Functional
 *   Complexity and Risk, each "calculated" or set manually; Exclude from analysis; estimated development
 *   time; the last analysis's testing level and time, and "use these for the next calculation".
 * - **analysis** (Folder, Group): Analyze — what every assessment requirement below would get — and Apply.
 * - anything else: the plain field list, as before.
 *
 * What ALM does itself, so this does not (probe 48): it recomputes the effective values and the risk on
 * the server whenever an input changes, so a save here is followed by a re-read, never by a client-side
 * guess. Testing level and time are only ever set by Analyze. Hours are whole numbers: ALM stores them as
 * an Integer and refuses a decimal.
 */
interface Props {
  project: string
  entityId: string
  typeId: string | null
  values: Record<string, string[]>
  writable: boolean
  /** The record changed on the server — re-read it. */
  onChanged: () => void
  /** What to show for a requirement type that takes no part in risk analysis. */
  fallback: ReactNode
}

const kindsByProject = new Map<string, Promise<Record<string, RiskKind>>>()

function kindsFor(project: string): Promise<Record<string, RiskKind>> {
  let p = kindsByProject.get(project)
  if (!p) {
    p = fetchRiskKinds(project)
    kindsByProject.set(project, p)
    p.catch(() => kindsByProject.delete(project))
  }
  return p
}

/** For tests: forget cached kinds. */
export function resetRiskKinds(): void {
  kindsByProject.clear()
}

export function RiskPanel({ project, entityId, typeId, values, writable, onChanged, fallback }: Props) {
  const [kind, setKind] = useState<RiskKind | 'loading' | 'unknown'>('loading')

  useEffect(() => {
    let live = true
    kindsFor(project).then(
      (kinds) => live && setKind((typeId && kinds[typeId]) || 'none'),
      () => live && setKind('unknown'),
    )
    return () => {
      live = false
    }
  }, [project, typeId])

  if (kind === 'loading') return <p className="risk-note">Loading…</p>
  if (kind === 'analysis') {
    return <AnalysisSection project={project} entityId={entityId} values={values} writable={writable} onChanged={onChanged} />
  }
  if (kind === 'assessment') {
    return <AssessmentSection project={project} entityId={entityId} values={values} writable={writable} onChanged={onChanged} />
  }
  return (
    <>
      <p className="risk-note">
        {kind === 'unknown'
          ? 'Could not tell whether this requirement type takes part in risk analysis.'
          : 'This requirement type takes no part in risk analysis.'}
      </p>
      {fallback}
    </>
  )
}

const one = (values: Record<string, string[]>, field: string) => (values[field] ?? [])[0] ?? ''

/** The four assessed dimensions: the effective value, the questionnaire's, and the manual override. */
const DIMENSIONS = [
  { label: 'Business Criticality', key: 'bsns-impact' },
  { label: 'Failure Probability', key: 'fail-prob' },
  { label: 'Functional Complexity', key: 'func-cmplx' },
  { label: 'Risk', key: 'risk' },
] as const

interface SectionProps {
  project: string
  entityId: string
  values: Record<string, string[]>
  writable: boolean
  onChanged: () => void
}

function AssessmentSection({ project, entityId, values, writable, onChanged }: SectionProps) {
  const [editing, setEditing] = useState(false)
  const v = (f: string) => one(values, f)
  const customResults = v('rbt-use-custom-tl-and-te') === 'Y'

  return (
    <div className="risk-panel">
      <div className="risk-head">
        <h4>
          Risk assessment{' '}
          <InfoTip label="risk assessment">
            ALM works out Risk from Business Criticality and Failure Probability, using this project’s risk policy.
            Each value is calculated from ALM’s assessment questions, or set manually here. ALM recalculates the
            effective values and the risk itself as soon as you save.
          </InfoTip>
        </h4>
        {writable && !editing && (
          <button type="button" className="btn" onClick={() => setEditing(true)}>
            Edit risk…
          </button>
        )}
      </div>

      {editing ? (
        <AssessmentForm
          project={project}
          entityId={entityId}
          values={values}
          onClose={() => setEditing(false)}
          onSaved={() => {
            setEditing(false)
            onChanged()
          }}
        />
      ) : (
        <dl className="risk-grid">
          {DIMENSIONS.map((d) => {
            const manual = v(`rbt-use-custom-${d.key}`) === 'Y'
            return (
              <div key={d.key} className="risk-pair">
                <dt>{d.label}</dt>
                <dd>
                  {v(`rbt-effective-${d.key}`) || '—'}
                  {v(`rbt-effective-${d.key}`) && (
                    <span className="risk-source">{manual ? 'set manually' : 'calculated'}</span>
                  )}
                </dd>
              </div>
            )
          })}
          <div className="risk-pair">
            <dt>Exclude from analysis</dt>
            <dd>{v('rbt-ignore-in-analysis') === 'Y' ? 'Yes' : 'No'}</dd>
          </div>
          <div className="risk-pair">
            <dt>Estimated development time</dt>
            <dd>{v('rbt-rnd-estim-effort-hours') ? `${v('rbt-rnd-estim-effort-hours')} h` : '—'}</dd>
          </div>
        </dl>
      )}

      <h4>
        Last analysis{' '}
        <InfoTip label="analysis results">
          Testing Level and Testing Time are set when the analysis requirement above this one is analyzed and the
          results applied. “Use these for the next calculation” makes the next analysis use your level and time
          instead of the calculated ones.
        </InfoTip>
      </h4>
      <dl className="risk-grid">
        <div className="risk-pair">
          <dt>Testing level</dt>
          <dd>{v('rbt-testing-level') || '—'}</dd>
        </div>
        <div className="risk-pair">
          <dt>Testing time</dt>
          <dd>{v('rbt-testing-hours') ? `${v('rbt-testing-hours')} h` : '—'}</dd>
        </div>
        <div className="risk-pair">
          <dt>Analyzed on</dt>
          <dd>{v('rbt-last-analysis-date') || 'Never'}</dd>
        </div>
        <div className="risk-pair">
          <dt>Based on analysis requirement</dt>
          <dd>{v('rbt-analysis-parent-req-id') ? `#${v('rbt-analysis-parent-req-id')}` : '—'}</dd>
        </div>
        {customResults && (
          <div className="risk-pair">
            <dt>Next calculation uses</dt>
            <dd>
              {v('rbt-custom-testing-level') || '—'} · {v('rbt-custom-testing-hours') || '0'} h
            </dd>
          </div>
        )}
      </dl>
    </div>
  )
}

const CALCULATED = ''

/** The draft the form edits; '' means "calculated" for a dimension and "from analysis" for results. */
interface Draft {
  manual: Record<string, string>
  exclude: boolean
  devHours: string
  resultLevel: string
  resultHours: string
}

function draftOf(values: Record<string, string[]>): Draft {
  const v = (f: string) => one(values, f)
  return {
    manual: Object.fromEntries(
      DIMENSIONS.map((d) => [d.key, v(`rbt-use-custom-${d.key}`) === 'Y' ? v(`rbt-custom-${d.key}`) : CALCULATED]),
    ),
    exclude: v('rbt-ignore-in-analysis') === 'Y',
    devHours: v('rbt-rnd-estim-effort-hours'),
    resultLevel: v('rbt-use-custom-tl-and-te') === 'Y' ? v('rbt-custom-testing-level') : CALCULATED,
    resultHours: v('rbt-custom-testing-hours'),
  }
}

/** The fields a draft would write, keyed by ALM field name. */
function fieldsOf(d: Draft, values: Record<string, string[]>): Record<string, string> {
  const out: Record<string, string> = {}
  for (const dim of DIMENSIONS) {
    const manual = d.manual[dim.key]
    out[`rbt-use-custom-${dim.key}`] = manual === CALCULATED ? 'N' : 'Y'
    // Keep the stored custom value when switching back to calculated: ALM keeps it too (probe 48).
    out[`rbt-custom-${dim.key}`] = manual === CALCULATED ? one(values, `rbt-custom-${dim.key}`) : manual
  }
  out['rbt-ignore-in-analysis'] = d.exclude ? 'Y' : 'N'
  out['rbt-rnd-estim-effort-hours'] = d.devHours.trim()
  out['rbt-use-custom-tl-and-te'] = d.resultLevel === CALCULATED ? 'N' : 'Y'
  out['rbt-custom-testing-level'] = d.resultLevel === CALCULATED ? one(values, 'rbt-custom-testing-level') : d.resultLevel
  out['rbt-custom-testing-hours'] = d.resultLevel === CALCULATED ? one(values, 'rbt-custom-testing-hours') : d.resultHours.trim()
  return out
}

/** ALM stores these hours as an Integer and refuses a decimal (probe 48). */
const wholeHours = (s: string) => s.trim() === '' || /^\d+$/.test(s.trim())

/** A Y/N flag ALM has never set reads back empty; it means N, so it is no change. */
const sameValue = (a: string, b: string, field: string) =>
  a === b || (field.startsWith('rbt-use-custom-') || field === 'rbt-ignore-in-analysis' ? (a || 'N') === (b || 'N') : false)

function AssessmentForm({
  project,
  entityId,
  values,
  onClose,
  onSaved,
}: {
  project: string
  entityId: string
  values: Record<string, string[]>
  onClose: () => void
  onSaved: () => void
}) {
  const [draft, setDraft] = useState(() => draftOf(values))
  const [choices, setChoices] = useState<Record<string, Choice[]> | null>(null)
  const [saving, setSaving] = useState(false)
  const [message, setMessage] = useState<{ tone: string; text: string } | null>(null)

  useEffect(() => {
    let live = true
    fetchChoices(project, 'requirements').then(
      (c) => live && setChoices(c),
      () => live && setChoices({}),
    )
    return () => {
      live = false
    }
  }, [project])

  const options = (field: string) => (choices?.[field] ?? []).map((c) => c.value)
  const hoursOk = wholeHours(draft.devHours) && (draft.resultLevel === CALCULATED || wholeHours(draft.resultHours))

  async function save() {
    const next = fieldsOf(draft, values)
    const changed: Record<string, FieldValue> = {}
    const baseline: Record<string, FieldValue> = {}
    for (const [field, value] of Object.entries(next)) {
      const was = one(values, field)
      if (!sameValue(value, was, field)) {
        changed[field] = value
        baseline[field] = values[field] ?? []
      }
    }
    if (Object.keys(changed).length === 0) {
      onClose()
      return
    }
    setSaving(true)
    setMessage(null)
    let result: WriteResult
    try {
      result = await updateRecord(project, 'requirements', entityId, changed, baseline)
    } catch (err) {
      setSaving(false)
      setMessage({ tone: 'error', text: err instanceof ApiError ? err.message : 'Could not save.' })
      return
    }
    setSaving(false)
    if (result.kind === 'committed' || (result.kind === 'unknown' && result.verified)) {
      onSaved()
      return
    }
    const m = outcomeMessage(result)
    setMessage({ tone: m.tone, text: `${m.title}. ${m.body}` })
  }

  return (
    <form
      className="risk-form"
      aria-label="Edit risk"
      onSubmit={(e) => {
        e.preventDefault()
        if (hoursOk && !saving) void save()
      }}
    >
      {DIMENSIONS.map((d) => (
        <label key={d.key} className="risk-field">
          <span>{d.label}</span>
          <select
            className="field"
            value={draft.manual[d.key]}
            onChange={(e) => setDraft({ ...draft, manual: { ...draft.manual, [d.key]: e.target.value } })}
          >
            <option value={CALCULATED}>
              Calculated{one(values, `rbt-${d.key}`) ? ` (${one(values, `rbt-${d.key}`)})` : ''}
            </option>
            {options(`rbt-custom-${d.key}`).map((o) => (
              <option key={o} value={o}>
                Set manually: {o}
              </option>
            ))}
          </select>
        </label>
      ))}
      <label className="risk-check">
        <input type="checkbox" checked={draft.exclude} onChange={(e) => setDraft({ ...draft, exclude: e.target.checked })} />
        Exclude from analysis
      </label>
      <label className="risk-field">
        <span>Estimated development time (whole hours)</span>
        <input
          className="field"
          inputMode="numeric"
          value={draft.devHours}
          aria-invalid={!wholeHours(draft.devHours) || undefined}
          onChange={(e) => setDraft({ ...draft, devHours: e.target.value })}
        />
      </label>
      <label className="risk-field">
        <span>Next calculation: testing level</span>
        <select
          className="field"
          value={draft.resultLevel}
          onChange={(e) => setDraft({ ...draft, resultLevel: e.target.value })}
        >
          <option value={CALCULATED}>From the analysis</option>
          {options('rbt-custom-testing-level').map((o) => (
            <option key={o} value={o}>
              Use {o}
            </option>
          ))}
        </select>
      </label>
      {draft.resultLevel !== CALCULATED && (
        <label className="risk-field">
          <span>Next calculation: testing time (whole hours)</span>
          <input
            className="field"
            inputMode="numeric"
            value={draft.resultHours}
            aria-invalid={!wholeHours(draft.resultHours) || undefined}
            onChange={(e) => setDraft({ ...draft, resultHours: e.target.value })}
          />
        </label>
      )}
      {!hoursOk && <p className="risk-note risk-error">ALM stores hours as whole numbers.</p>}
      {message && (
        <p className={`risk-note${message.tone === 'error' ? ' risk-error' : ''}`} role="alert">
          {message.text}
        </p>
      )}
      <div className="risk-actions">
        <button type="submit" className="btn btn-primary" disabled={!hoursOk || saving}>
          {saving ? 'Saving…' : 'Save'}
        </button>
        <button type="button" className="btn" onClick={onClose} disabled={saving}>
          Cancel
        </button>
      </div>
    </form>
  )
}

function AnalysisSection({ project, entityId, values, writable, onChanged }: SectionProps) {
  const [analysis, setAnalysis] = useState<RiskAnalysis | null>(null)
  const [busy, setBusy] = useState<'analyzing' | 'applying' | 'refreshing' | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [applied, setApplied] = useState<RiskApplied | null>(null)

  async function refreshPolicy() {
    setBusy('refreshing')
    setError(null)
    try {
      await refreshRiskPolicy(project)
    } catch (err) {
      const status = err instanceof ApiError ? err.status : null
      setError(
        status === 503
          ? 'This server does not have Alt-ALM’s Windows add-on for ALM (the OTA sidecar), so the policy cannot be read from ALM here.'
          : `ALM’s desktop API could not read the policy${err instanceof ApiError && err.detail ? `: ${err.detail}` : '.'}`,
      )
      setBusy(null)
      return
    }
    setBusy(null)
    await analyze()
  }

  async function analyze() {
    setBusy('analyzing')
    setError(null)
    setApplied(null)
    try {
      setAnalysis(await fetchRiskAnalysis(project, entityId))
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not analyze.')
    }
    setBusy(null)
  }

  async function apply() {
    setBusy('applying')
    setError(null)
    try {
      const result = await applyRiskAnalysis(project, entityId)
      setApplied(result)
      setAnalysis(result.analysis)
      onChanged()
    } catch (err) {
      setError(err instanceof ApiError ? err.message : 'Could not apply the analysis.')
    }
    setBusy(null)
  }

  const r = analysis?.result
  const saved = applied?.writes.filter((w) => w.outcome === 'COMMITTED' || w.outcome === 'UNKNOWN') ?? []
  const failed = applied?.writes.filter((w) => w.outcome !== 'COMMITTED' && w.outcome !== 'UNKNOWN') ?? []

  return (
    <div className="risk-panel">
      <div className="risk-head">
        <h4>
          Risk analysis{' '}
          <InfoTip label="risk analysis">
            Works out a Testing Level and Testing Time for every assessed requirement below this one, from its Risk
            and Functional Complexity and this project’s testing policy. Analyze only shows the result; Apply to
            children saves it on each of them. Requirements without all three values, or excluded, are listed
            but not changed.
          </InfoTip>
        </h4>
        <button type="button" className="btn" onClick={() => void analyze()} disabled={busy !== null}>
          {busy === 'analyzing' ? 'Analyzing…' : 'Analyze'}
        </button>
      </div>
      <p className="risk-note">Last analyzed: {one(values, 'rbt-last-analysis-date') || 'never'}</p>

      {error && (
        <p className="risk-note risk-error" role="alert">
          {error}
        </p>
      )}

      {analysis && !analysis.available && (
        <p className="risk-note" role="status">
          {analysis.unavailableReason}
        </p>
      )}
      {analysis && !analysis.policySource && (
        <p className="risk-note">
          <button type="button" className="btn" onClick={() => void refreshPolicy()} disabled={busy !== null}>
            {busy === 'refreshing' ? 'Reading policy…' : 'Read policy from ALM'}
          </button>{' '}
          <InfoTip label="read policy from ALM">
            ALM keeps the testing policy where only its desktop interface can read it. This asks the server’s Windows
            add-on to read it now. Nothing in ALM is changed.
          </InfoTip>
        </p>
      )}

      {r && (
        <>
          <p className="risk-totals" role="status">
            {r.analyzed} analyzed · {r.notAssessed} not assessed · {r.excluded} excluded · total testing time{' '}
            <strong>
              {r.requiredTestingHours} {analysis?.timeUnits?.toLowerCase() || 'hours'}
            </strong>
            {r.requiredDevelopmentHours > 0 && <> · development {r.requiredDevelopmentHours} h</>}
          </p>
          {analysis?.policyGrid && <RiskHeatGrid grid={analysis.policyGrid} rows={r.rows} />}
          {r.rows.length === 0 ? (
            <p className="risk-note">No assessment requirements below this one.</p>
          ) : (
            <table className="risk-table">
              <thead>
                <tr>
                  <th scope="col">Requirement</th>
                  <th scope="col">Risk</th>
                  <th scope="col">Complexity</th>
                  <th scope="col">Testing level</th>
                  <th scope="col">Time (h)</th>
                </tr>
              </thead>
              <tbody>
                {r.rows.map((row) => (
                  <tr key={row.id} className={row.status !== 'ANALYZED' ? 'is-skipped' : undefined}>
                    <td>
                      <span className="risk-id">#{row.id}</span> {row.name}
                    </td>
                    {row.status === 'ANALYZED' ? (
                      <>
                        <td>{row.risk}</td>
                        <td>{row.functionalComplexity}</td>
                        <td>
                          {row.testingLevel}
                          {row.custom && <span className="risk-source">custom</span>}
                        </td>
                        <td
                          className="risk-num"
                          title={row.exactHours !== row.testingHours ? `Exactly ${row.exactHours} h; ALM stores whole hours` : undefined}
                        >
                          {row.testingHours}
                        </td>
                      </>
                    ) : (
                      <td colSpan={4} className="risk-skip">
                        {row.note}
                      </td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          {analysis?.policySource && <p className="risk-source-line">Policy: {analysis.policySource}</p>}
          {writable && r.analyzed > 0 && (
            <div className="risk-actions">
              <button type="button" className="btn btn-primary" onClick={() => void apply()} disabled={busy !== null}>
                {busy === 'applying' ? 'Applying…' : `Apply to ${r.analyzed} ${r.analyzed === 1 ? 'requirement' : 'requirements'}`}
              </button>
            </div>
          )}
        </>
      )}

      {applied && (
        <p className={`risk-note${failed.length > 0 ? ' risk-error' : ''}`} role="status">
          Saved on {saved.length} of {applied.writes.length} records.
          {failed.length > 0 && <> Not saved: {failed.map((w) => `#${w.id} (${w.detail ?? w.outcome})`).join(', ')}.</>}
        </p>
      )}
    </div>
  )
}
