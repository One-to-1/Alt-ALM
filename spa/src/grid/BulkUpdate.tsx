import { useEffect, useId, useRef, useState } from 'react'
import type { Choice, FieldValue, GridColumn, GridRow, WriteResult } from '../api/client.ts'
import { fetchChoices, updateRecord } from '../api/client.ts'
import { FieldInput } from '../detail/FieldInput.tsx'
import { editableColumns } from '../detail/fieldRules.ts'
import './BulkUpdate.css'
import { InfoTip } from '../shell/InfoTip.tsx'

interface Props {
  project: string
  collection: string
  columns: GridColumn[]
  /** The selected rows, as the grid displayed them — each row's value is its own baseline. */
  rows: GridRow[]
  /** Re-read the grid. Called once the loop ends, however it ended. */
  onFinished: () => void
  onClose: () => void
}

type RowOutcome = { id: string; name: string; result: WriteResult }

/**
 * Sets one field to one value on every selected record — ALM's "Update Selected" (#106).
 *
 * ⚠️ **A loop of single writes, not a batch.** This deployment has no bulk write endpoint (probe 29),
 * and the BFF deliberately offers none: a batch route would imply an atomicity nobody can deliver.
 * So there is **no transaction** — a run that stops halfway has changed exactly the rows it reports,
 * and the UI says which rather than offering an undo that cannot exist.
 *
 * Each row is its own write with its own outcome, sent one after another. A row's baseline is the
 * value the grid showed for it, so a row someone else changed meanwhile comes back as a conflict
 * rather than being silently overwritten. An `unknown` row (an ALM 5xx) is **never retried** — it may
 * have committed — and is reported as such.
 */
export function BulkUpdate({ project, collection, columns, rows, onFinished, onClose }: Props) {
  const ids = useId()
  const fields = editableColumns(columns).sort((a, b) => (a.label || a.name).localeCompare(b.label || b.name))
  const [fieldName, setFieldName] = useState('')
  const [values, setValues] = useState<string[]>([])
  const [choices, setChoices] = useState<Record<string, Choice[]> | null>(null)
  const [running, setRunning] = useState(false)
  const [outcomes, setOutcomes] = useState<RowOutcome[]>([])
  const [stopped, setStopped] = useState(false)
  const stopRequested = useRef(false)

  // Same rule as the record editor: a list that cannot be read degrades to a text box, never to a
  // dropdown nobody can satisfy.
  useEffect(() => {
    let cancelled = false
    fetchChoices(project, collection)
      .then((loaded) => !cancelled && setChoices(loaded))
      .catch(() => !cancelled && setChoices(null))
    return () => {
      cancelled = true
    }
  }, [project, collection])

  const column = fields.find((c) => c.name === fieldName)
  const started = outcomes.length > 0 || running
  const canRun = column !== undefined && !started

  const toWire = (c: GridColumn, v: string[]): FieldValue => (c.multiValue ? v : (v[0] ?? ''))

  async function run() {
    if (!column) return
    setRunning(true)
    stopRequested.current = false
    const done: RowOutcome[] = []
    for (const row of rows) {
      // Checked between rows, never mid-request: a write in flight cannot be recalled.
      if (stopRequested.current) {
        setStopped(true)
        break
      }
      const name = row.values.name?.[0] ?? ''
      let result: WriteResult
      try {
        result = await updateRecord(
          project,
          collection,
          row.id,
          { [column.name]: toWire(column, values) },
          { [column.name]: toWire(column, row.values[column.name] ?? []) },
        )
      } catch (error) {
        // A thrown error is transport or access, never an outcome: nothing reached ALM's answer.
        result = {
          kind: 'rejected',
          errorId: 'altalm.transport',
          detail: error instanceof Error ? error.message : 'The request failed.',
        }
      }
      done.push({ id: row.id, name, result })
      setOutcomes([...done])
    }
    setRunning(false)
    onFinished()
  }

  const count = (pred: (r: WriteResult) => boolean) => outcomes.filter((o) => pred(o.result)).length
  const updated = count((r) => r.kind === 'committed' || (r.kind === 'unknown' && r.verified))
  const unknown = count((r) => r.kind === 'unknown' && !r.verified)
  const failed = outcomes.length - updated - unknown
  const notReached = rows.length - outcomes.length

  return (
    <section className="bulk-update" aria-label="Update selected records">
      <div className="bulk-update-head">
        <h3>
          Update {rows.length} selected {rows.length === 1 ? 'record' : 'records'}{' '}
          <InfoTip label="bulk update">
            Sets one field to the same value on every selected record. Each record is saved on its own, so some
            can succeed while others fail, and each row shows its result. A record someone else changed since you
            loaded it is not overwritten. “Unknown” means ALM did not confirm the save; it may have gone through, so check
            that record before trying again.
          </InfoTip>
        </h3>
        {!running && (
          <button type="button" className="btn" onClick={onClose}>
            {started ? 'Close' : 'Cancel'}
          </button>
        )}
      </div>

      {!started && (
        <>
          <div className="bulk-update-form">
            <label htmlFor={`${ids}-field`}>Field</label>
            <select
              id={`${ids}-field`}
              value={fieldName}
              onChange={(e) => {
                setFieldName(e.target.value)
                setValues([])
              }}
            >
              <option value="">Choose a field…</option>
              {fields.map((c) => (
                <option key={c.name} value={c.name}>
                  {c.label || c.name}
                </option>
              ))}
            </select>
            {column && (
              <>
                <label htmlFor={`${ids}-${column.name}`}>New value</label>
                <FieldInput
                  column={column}
                  values={values}
                  choices={choices}
                  onChange={setValues}
                  idPrefix={ids}
                />
              </>
            )}
          </div>
          <p className="bulk-update-note">
            Each record is saved on its own, one after another. If something stops part-way, the
            records already saved stay saved — there is no undo.
          </p>
          <button type="button" className="btn" disabled={!canRun} onClick={() => void run()}>
            {/* An empty value CLEARS the field everywhere — say so on the button, not after. */}
            {column && values.every((v) => v === '')
              ? `Clear ${column.label || column.name} on ${rows.length} ${rows.length === 1 ? 'record' : 'records'}`
              : `Update ${rows.length} ${rows.length === 1 ? 'record' : 'records'}`}
          </button>
        </>
      )}

      {started && (
        <>
          <p className="bulk-update-summary" role="status">
            {running
              ? `Saving ${outcomes.length + 1} of ${rows.length}…`
              : `${updated} updated` +
                (failed > 0 ? `, ${failed} not updated` : '') +
                (unknown > 0 ? `, ${unknown} unknown` : '') +
                (notReached > 0 ? `, ${notReached} not attempted${stopped ? ' (stopped)' : ''}` : '') +
                '.'}
          </p>
          {running && (
            <button
              type="button"
              className="btn"
              onClick={() => {
                stopRequested.current = true
              }}
            >
              Stop after this record
            </button>
          )}
          {unknown > 0 && !running && (
            <p className="bulk-update-note bulk-update-warn">
              ALM answered some saves with a server error, and a check could not tell whether they took
              effect. Look at those records before changing them again — do not repeat the update blindly.
            </p>
          )}
          <ul className="bulk-update-results" aria-label="Result per record">
            {outcomes.map((o) => (
              <li key={o.id} className={`bulk-update-row bulk-${tone(o.result)}`}>
                <span className="bulk-update-id">{o.id}</span>
                <span className="bulk-update-name">{o.name}</span>
                <span className="bulk-update-outcome">{describe(o.result)}</span>
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  )
}

function tone(r: WriteResult): 'ok' | 'unknown' | 'error' {
  if (r.kind === 'committed' || (r.kind === 'unknown' && r.verified)) return 'ok'
  return r.kind === 'unknown' ? 'unknown' : 'error'
}

/** One line per outcome, in words — colour is never the only signal. */
function describe(r: WriteResult): string {
  switch (r.kind) {
    case 'committed':
      return 'Updated'
    case 'unknown':
      return r.verified
        ? 'Updated (ALM reported an error, but the new value was found)'
        : 'Unknown — ALM reported an error; check this record'
    case 'rejected':
      return `Refused: ${r.detail || 'ALM rejected the change'}`
    case 'invalid':
      return `Not sent: ${r.problems.map((p) => p.detail).join('; ') || 'the value is not valid for this field'}`
    case 'conflict':
      return 'Not updated: someone changed this record since the grid was loaded'
  }
}
