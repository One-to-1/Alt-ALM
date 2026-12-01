import { useId, useState } from 'react'
import type { FieldValue, WriteResult } from '../api/client.ts'
import { ApiError, addTestParameter, editTestParameter } from '../api/client.ts'
import { memoToPlainText } from './richText.ts'

/** The parameter being edited: its id and its row as read (raw values — a memo is HTML). */
export interface EditedParameter {
  id: string
  values: Record<string, string[]>
}

interface Props {
  project: string
  testId: string
  /**
   * Names of the test's OTHER parameters, for the duplicate check. When editing, the edited row's
   * own name is left out by the caller, so changing only its case is not flagged as a clash.
   */
  existingNames: string[]
  /** Present when editing an existing parameter; absent when adding one. */
  editing?: EditedParameter
  /** Re-read the tab after a parameter was (or verifiably was) written. */
  onAdded: () => void
  onClose: () => void
}

type Note = { tone: 'warn' | 'error'; text: string }

/** The plain text a memo field shows. ALM stores these wrapped or not (probe 41); either reads the same. */
const textOf = (values: string[] | undefined) => memoToPlainText(values?.[0] ?? '')

/**
 * Adds one parameter to a test, or edits one in place: name, default value, description — the three
 * things ALM's own "New Parameter" dialog asks for.
 *
 * Plain text inputs, deliberately. Both optional fields are memo fields in ALM, but a parameter's
 * default value is a value (`firefox`, `42`, `a<b`), not a document; the BFF escapes it so markup
 * characters are stored as characters.
 *
 * ⚠️ ALM refuses a name already on the test **case-insensitively** (`Browser` vs `browser`), and does
 * it with an HTTP 500 (probe 41) — for a rename as much as for a create. The BFF reports that as
 * `rejected`, so it is safe either way — but the check here catches it before a request is spent,
 * and says so in the user's terms.
 *
 * Editing sends **only the fields that changed**, each with the value it was read as. Renaming a
 * parameter that steps use is fine: ALM rewrites their `<<<token>>>`s to the new name (probe 41).
 */
export function ParameterAdder({ project, testId, existingNames, editing, onAdded, onClose }: Props) {
  const ids = useId()
  const initial = {
    name: editing?.values.name?.[0] ?? '',
    defaultValue: editing ? textOf(editing.values['default-value']) : '',
    description: editing ? textOf(editing.values.description) : '',
  }
  const [name, setName] = useState(initial.name)
  const [defaultValue, setDefaultValue] = useState(initial.defaultValue)
  const [description, setDescription] = useState(initial.description)
  const [saving, setSaving] = useState(false)
  const [note, setNote] = useState<Note | null>(null)

  const trimmed = name.trim()
  const clash = existingNames.find((n) => n.toLowerCase() === trimmed.toLowerCase())

  /** The edit as it would be sent: only what differs from the row as read. */
  const changes: { name?: string; description?: string; defaultValue?: string } = {}
  if (editing) {
    if (trimmed !== initial.name.trim()) changes.name = trimmed
    if (defaultValue.trim() !== initial.defaultValue.trim()) changes.defaultValue = defaultValue.trim()
    if (description.trim() !== initial.description.trim()) changes.description = description.trim()
  }
  const changed = Object.keys(changes).length > 0
  const canSave = trimmed !== '' && !clash && !saving && (!editing || changed)

  async function send(): Promise<WriteResult> {
    if (!editing) {
      return addTestParameter(project, testId, {
        name: trimmed,
        defaultValue: defaultValue.trim() || undefined,
        description: description.trim() || undefined,
      })
    }
    // The baseline is the RAW value of each changed field — what ALM holds, not what the form shows.
    const expected: Record<string, FieldValue> = {}
    if (changes.name !== undefined) expected.name = editing.values.name ?? []
    if (changes.defaultValue !== undefined) expected['default-value'] = editing.values['default-value'] ?? []
    if (changes.description !== undefined) expected.description = editing.values.description ?? []
    return editTestParameter(project, testId, editing.id, changes, expected)
  }

  async function save() {
    if (!canSave) return
    setSaving(true)
    setNote(null)
    try {
      const result = await send()
      if (result.kind === 'committed' || (result.kind === 'unknown' && result.verified)) {
        onAdded()
        onClose()
        return
      }
      if (result.kind === 'unknown') {
        // ⚠️ No retry and no form left open to resubmit: the write may have landed. Re-reading the
        // tab is the one useful next step, and it is what a refresh of the record does.
        onAdded()
        setNote({ tone: 'warn', text: result.detail })
        return
      }
      if (result.kind === 'rejected') {
        setNote({ tone: 'error', text: result.detail || 'ALM refused the parameter.' })
        return
      }
      if (result.kind === 'conflict') {
        // Someone changed this parameter since the tab was read. The re-read shows what they wrote;
        // the form stays so the user's own text is not lost.
        onAdded()
        setNote({
          tone: 'warn',
          text: 'Someone else changed this parameter since it was shown. Check its current values, then save again if your change still applies.',
        })
        return
      }
      setNote({ tone: 'error', text: `The parameter could not be ${editing ? 'saved' : 'added'}.` })
    } catch (err: unknown) {
      setNote({
        tone: 'error',
        text: err instanceof ApiError ? err.message : `The parameter could not be ${editing ? 'saved' : 'added'}.`,
      })
    } finally {
      setSaving(false)
    }
  }

  const label = editing ? `Edit parameter ${initial.name}` : 'New parameter'
  return (
    <form
      className="param-adder"
      aria-label={label}
      onSubmit={(e) => {
        e.preventDefault()
        void save()
      }}
    >
      <div className="param-adder-fields">
        <label htmlFor={`${ids}-name`}>Name</label>
        <input
          id={`${ids}-name`}
          value={name}
          onChange={(e) => setName(e.target.value)}
          maxLength={255}
          required
          autoFocus
          aria-invalid={clash ? true : undefined}
          aria-describedby={clash ? `${ids}-clash` : undefined}
        />
        <label htmlFor={`${ids}-default`}>Default value</label>
        <input
          id={`${ids}-default`}
          value={defaultValue}
          onChange={(e) => setDefaultValue(e.target.value)}
        />
        <label htmlFor={`${ids}-desc`}>Description</label>
        <input
          id={`${ids}-desc`}
          value={description}
          onChange={(e) => setDescription(e.target.value)}
        />
      </div>
      {clash && (
        <p id={`${ids}-clash`} className="related-note related-note-error">
          This test already has a parameter named “{clash}”. ALM treats names that differ only in
          case as the same.
        </p>
      )}
      {note && (
        <p className={`related-note related-note-${note.tone}`} role="alert">
          {note.text}
        </p>
      )}
      <div className="param-adder-actions">
        {/* No Cancel when adding: the tab's own "Add parameter…" toggle reads "Cancel" while this is
            open, and two Cancels a few pixels apart (seen in Firefox) ask which one is real. An edit
            is opened from a row, so it has nothing else to close it. */}
        <button type="submit" className="related-link-add" disabled={!canSave}>
          {editing ? (saving ? 'Saving…' : 'Save parameter') : saving ? 'Adding…' : 'Add parameter'}
        </button>
        {editing && (
          <button type="button" className="related-link-add" onClick={onClose} disabled={saving}>
            Cancel
          </button>
        )}
      </div>
    </form>
  )
}
