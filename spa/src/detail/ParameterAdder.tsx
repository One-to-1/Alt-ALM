import { useId, useState } from 'react'
import { ApiError, addTestParameter } from '../api/client.ts'

interface Props {
  project: string
  testId: string
  /** Names already on the test, for the duplicate check. */
  existingNames: string[]
  /** Re-read the tab after a parameter was (or verifiably was) added. */
  onAdded: () => void
  onClose: () => void
}

type Note = { tone: 'warn' | 'error'; text: string }

/**
 * Adds one parameter to a test: name, default value, description — the three things ALM's own
 * "New Parameter" dialog asks for.
 *
 * Plain text inputs, deliberately. Both optional fields are memo fields in ALM, but a parameter's
 * default value is a value (`firefox`, `42`, `a<b`), not a document; the BFF escapes it so markup
 * characters are stored as characters.
 *
 * ⚠️ ALM refuses a name already on the test **case-insensitively** (`Browser` vs `browser`), and does
 * it with an HTTP 500 (probe 41). The BFF reports that as `rejected`, so it is safe either way — but
 * the check here catches it before a request is spent, and says so in the user's terms.
 */
export function ParameterAdder({ project, testId, existingNames, onAdded, onClose }: Props) {
  const ids = useId()
  const [name, setName] = useState('')
  const [defaultValue, setDefaultValue] = useState('')
  const [description, setDescription] = useState('')
  const [saving, setSaving] = useState(false)
  const [note, setNote] = useState<Note | null>(null)

  const trimmed = name.trim()
  const clash = existingNames.find((n) => n.toLowerCase() === trimmed.toLowerCase())
  const canSave = trimmed !== '' && !clash && !saving

  async function save() {
    if (!canSave) return
    setSaving(true)
    setNote(null)
    try {
      const result = await addTestParameter(project, testId, {
        name: trimmed,
        defaultValue: defaultValue.trim() || undefined,
        description: description.trim() || undefined,
      })
      if (result.kind === 'committed' || (result.kind === 'unknown' && result.verified)) {
        onAdded()
        onClose()
        return
      }
      if (result.kind === 'unknown') {
        // ⚠️ No retry and no form left open to resubmit: the parameter may exist. Re-reading the
        // tab is the one useful next step, and it is what a refresh of the record does.
        onAdded()
        setNote({ tone: 'warn', text: result.detail })
        return
      }
      if (result.kind === 'rejected') {
        setNote({ tone: 'error', text: result.detail || 'ALM refused the parameter.' })
        return
      }
      setNote({ tone: 'error', text: 'The parameter could not be added.' })
    } catch (err: unknown) {
      setNote({
        tone: 'error',
        text: err instanceof ApiError ? err.message : 'The parameter could not be added.',
      })
    } finally {
      setSaving(false)
    }
  }

  return (
    <form
      className="param-adder"
      aria-label="New parameter"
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
        {/* No Cancel here: the tab's own "Add parameter…" toggle reads "Cancel" while this is
            open, and two Cancels a few pixels apart (seen in Firefox) ask which one is real. */}
        <button type="submit" className="related-link-add" disabled={!canSave}>
          {saving ? 'Adding…' : 'Add parameter'}
        </button>
      </div>
    </form>
  )
}
