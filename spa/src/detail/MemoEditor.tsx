import { useEffect, useMemo, useRef, useState } from 'react'
import {
  attachmentImageUrl,
  fetchMemoImageSrc,
  updateRecord,
  uploadMemoImage,
  type WriteResult,
} from '../api/client.ts'
import { memoForEditing, memoFromEditor, sanitizePaste, type MemoImages } from './richText.ts'
import { mayKeepEditing, outcomeMessage } from './writeOutcome.ts'
import './MemoEditor.css'

interface Props {
  project: string
  collection: string
  recordId: string
  field: string
  label: string
  /** The memo exactly as read - the baseline the stale-write check compares against. */
  raw: string
  images?: MemoImages
  onReload: () => void
  onClose: () => void
}

/** The formatting the toolbar offers: what every ALM memo sanitiser keeps (probe 27). Nothing it would drop. */
const COMMANDS: { command: string; label: string; glyph: string; keys?: string }[] = [
  { command: 'bold', label: 'Bold', glyph: 'B', keys: 'Ctrl+B' },
  { command: 'italic', label: 'Italic', glyph: 'I', keys: 'Ctrl+I' },
  { command: 'underline', label: 'Underline', glyph: 'U', keys: 'Ctrl+U' },
  { command: 'insertUnorderedList', label: 'Bulleted list', glyph: '•' },
  { command: 'insertOrderedList', label: 'Numbered list', glyph: '1.' },
  { command: 'removeFormat', label: 'Clear formatting', glyph: 'Tx' },
]

/**
 * Editing one memo field as the rich text it is (P5, #26/#191).
 *
 * <h2>What makes this safe to save</h2>
 *
 * 1. **A memo PUT replaces the field** (probe 30) - so this is never offered on the comment field, which has its
 *    own append-only box, and the save carries the memo as read as its baseline: a memo somebody else changed
 *    since is refused as a conflict, not overwritten.
 * 2. **Nothing reaches the editor unsanitised.** The memo goes in through {@link memoForEditing}; a paste goes
 *    through {@link sanitizePaste} before it lands; a drop is refused. The editor's own DOM is still sanitised
 *    again on the way out ({@link memoFromEditor}), because contentEditable is a browser's idea of HTML, not ours.
 * 3. **Images survive an edit.** Each keeps the source ALM stored, whether or not Alt-ALM can show it.
 * 4. **Typed `<` and `>` are text.** The browser serialises them as `&lt;`/`&gt;`, which is also exactly the
 *    entity-encoded form a `<<<parameter>>>` token must take in ALM (data-model §6).
 *
 * The outcome handling is {@link RecordEditor}'s: an unknown result offers only a reload, never a second save.
 */
export function MemoEditor({ project, collection, recordId, field, label, raw, images, onReload, onClose }: Props) {
  const box = useRef<HTMLDivElement>(null)
  // Computed once per memo: re-seeding the editor on every render would throw away what the user typed.
  const seed = useMemo(() => memoForEditing(raw, images), [raw, images])
  const initial = useMemo(() => memoFromEditor(seed), [seed])
  const [current, setCurrent] = useState(initial)
  const [saving, setSaving] = useState(false)
  const [result, setResult] = useState<WriteResult | null>(null)
  const [imageNote, setImageNote] = useState<string | null>(null)
  const [uploading, setUploading] = useState(false)
  const picker = useRef<HTMLInputElement>(null)
  /** Where the caret was when "Insert image" was pressed: the file dialog takes focus, and the selection with it. */
  const caret = useRef<Range | null>(null)

  useEffect(() => {
    // ⚠️ The editor's one HTML sink. `seed` is memoForEditing's output and nothing else; a second innerHTML
    // assignment anywhere in this component is a bug until proven otherwise.
    if (box.current) box.current.innerHTML = seed
    setCurrent(memoFromEditor(seed))
  }, [seed])

  const changed = current !== initial
  const locked = result !== null && !mayKeepEditing(result)
  const message = result ? outcomeMessage(result) : null

  function sync() {
    if (box.current) setCurrent(memoFromEditor(box.current.innerHTML))
  }

  function run(command: string) {
    box.current?.focus()
    // execCommand is deprecated but is still the only editing API every browser implements on
    // contentEditable; the output is re-sanitised on save regardless of what it produces.
    document.execCommand(command)
    sync()
  }

  function rememberCaret() {
    const sel = window.getSelection()
    caret.current =
      sel && sel.rangeCount > 0 && box.current?.contains(sel.anchorNode) ? sel.getRangeAt(0).cloneRange() : null
  }

  /**
   * Files the image, then puts it into the memo where the caret was. The element is built here, never parsed
   * from text: its `src` is our own image route (to show it now) and its `data-alm-src` the absolute ALM
   * address the BFF built (to save) - exactly the pair {@link memoForEditing} produces for an existing image.
   */
  async function insertImage(file: File) {
    setUploading(true)
    setImageNote(null)
    try {
      const r = await uploadMemoImage(project, collection, recordId, file)
      const id = r.kind === 'committed' ? r.id : r.kind === 'unknown' && r.verified ? r.id : null
      if (!id) {
        setImageNote(outcomeMessage(r).body)
        return
      }
      const where = await fetchMemoImageSrc(project, collection, recordId, id)
      const img = document.createElement('img')
      img.setAttribute('src', attachmentImageUrl(project, collection, recordId, id))
      img.setAttribute('data-alm-src', where.src)
      img.setAttribute('alt', where.name)
      box.current?.focus()
      const sel = window.getSelection()
      if (sel && caret.current) {
        sel.removeAllRanges()
        sel.addRange(caret.current)
      }
      document.execCommand('insertHTML', false, img.outerHTML)
      sync()
      setImageNote(`Filed on the record as "${where.name}" - it stays there even if this edit is cancelled.`)
    } catch (error) {
      setImageNote(error instanceof Error ? error.message : 'The image could not be added.')
    } finally {
      setUploading(false)
    }
  }

  async function save() {
    if (!changed || !box.current) return
    setSaving(true)
    setResult(null)
    try {
      const body = memoFromEditor(box.current.innerHTML)
      const value = body === '' ? '' : `<html><body>${body}</body></html>`
      const r = await updateRecord(project, collection, recordId, { [field]: value }, { [field]: raw })
      setResult(r)
      if (r.kind === 'committed') {
        onReload()
        onClose()
      }
    } catch (error) {
      setResult({
        kind: 'rejected',
        errorId: 'altalm.transport',
        detail: error instanceof Error ? error.message : 'The save could not be completed.',
      })
    } finally {
      setSaving(false)
    }
  }

  function act(action: string) {
    if (action === 'reload' || action === 'reloadAndReapply') {
      onReload()
      onClose()
    } else if (action === 'retry') {
      void save()
    } else {
      setResult(null)
      if (result && !mayKeepEditing(result)) onClose()
    }
  }

  return (
    <div className="memo-editor">
      {message && (
        <div className={`record-editor-banner tone-${message.tone}`} role="status">
          <strong>{message.title}</strong>
          <p>{message.body}</p>
          <div className="record-editor-banner-actions">
            {message.actions.map((action) => (
              <button type="button" key={action} onClick={() => act(action)}>
                {action === 'reload' || action === 'reloadAndReapply'
                  ? 'Reload the record'
                  : action === 'retry'
                    ? 'Try again'
                    : 'Dismiss'}
              </button>
            ))}
          </div>
        </div>
      )}

      <div className="memo-editor-toolbar" role="toolbar" aria-label={`Format ${label}`}>
        <button
          type="button"
          className="memo-editor-tool tool-image"
          aria-label="Insert image"
          title="Insert image (PNG, JPEG or GIF) - filed on the record as an attachment"
          disabled={locked || saving || uploading}
          onMouseDown={(e) => {
            e.preventDefault()
            rememberCaret()
            picker.current?.click()
          }}
        >
          {uploading ? '…' : 'Img'}
        </button>
        <input
          ref={picker}
          type="file"
          accept="image/png,image/jpeg,image/gif"
          hidden
          onChange={(e) => {
            const file = e.target.files?.[0]
            e.target.value = ''
            if (file) void insertImage(file)
          }}
        />
        {COMMANDS.map((c) => (
          <button
            type="button"
            key={c.command}
            className={`memo-editor-tool tool-${c.command}`}
            aria-label={c.label}
            title={c.keys ? `${c.label} (${c.keys})` : c.label}
            disabled={locked || saving}
            // mousedown, not click: a click moves focus to the button first and the selection with it.
            onMouseDown={(e) => {
              e.preventDefault()
              run(c.command)
            }}
          >
            {c.glyph}
          </button>
        ))}
      </div>

      <div
        ref={box}
        className="memo-editor-body"
        role="textbox"
        aria-multiline="true"
        aria-label={label}
        contentEditable={!locked && !saving}
        suppressContentEditableWarning
        onInput={sync}
        onPaste={(e) => {
          e.preventDefault()
          const html = e.clipboardData.getData('text/html')
          if (html) document.execCommand('insertHTML', false, sanitizePaste(html))
          else document.execCommand('insertText', false, e.clipboardData.getData('text/plain'))
          sync()
        }}
        onDrop={(e) => e.preventDefault()}
      />

      {imageNote && (
        <p className="detail-note" role="status">
          {imageNote}
        </p>
      )}

      <p className="detail-note">
        Saved as ALM stores it, a whole HTML document. Images keep where they live; ones Alt-ALM cannot show are
        outlined, and still saved.
      </p>

      <div className="record-editor-actions">
        {!locked && (
          <button type="button" onClick={() => void save()} disabled={saving || !changed}>
            {saving ? 'Saving…' : changed ? `Save ${label.toLowerCase()}` : 'No changes'}
          </button>
        )}
        <button type="button" onClick={onClose} disabled={saving}>
          {locked ? 'Close' : 'Cancel'}
        </button>
      </div>
    </div>
  )
}
