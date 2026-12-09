import { useState } from 'react'
import { ApiError, duplicateRecord } from '../api/client.ts'
import { recordLink } from '../shell/urlState.ts'
import { MenuButton } from '../shell/MenuButton.tsx'
import type { MenuItem } from '../shell/MenuButton.tsx'
import { MoreIcon } from '../shell/icons.tsx'

/** The record kinds ALM's Copy/Paste covers and the BFF duplicates (DuplicateService.DUPLICABLE). */
export const DUPLICABLE: ReadonlySet<string> = new Set(['requirements', 'tests', 'test-sets', 'defects'])

type Note = { tone: 'success' | 'warning' | 'error'; text: string }

/**
 * The record's More menu: Copy link, Duplicate, Move to… and - after a rule, in red - Delete (user, 2026-12-04 - from ALM's own
 * Copy URL and Copy/Paste; critique 2026-12-04 moved Delete out from beside Edit, where it looked like Edit).
 *
 * Duplicate puts "{name} (copy)" beside the original, with a test's parameters and design steps. Its outcome follows
 * the write rules: an UNKNOWN copy may exist, so it is never offered again from here - the list is reloaded instead.
 */
export function RecordTools({
  project,
  collection,
  id,
  writable,
  onDuplicated,
  onMove,
  onDelete,
}: {
  project: string
  collection: string
  id: string
  writable: boolean
  /** The copy's id when known, null when a copy may exist but its id is not. Omit to hide Duplicate. */
  onDuplicated?: (id: string | null) => void
  /** Opens the host's move picker (probe 72). Omit to leave Move to… out. */
  onMove?: () => void
  /** Opens the host's delete confirmation. Omit to leave Delete out. */
  onDelete?: () => void
}) {
  const [busy, setBusy] = useState(false)
  const [note, setNote] = useState<Note | null>(null)
  // A folder is not a record a link can reopen by module; Copy link is for records only.
  const linkable = !collection.endsWith('-folders')

  const copyLink = async () => {
    const link = recordLink(project, collection, id)
    try {
      await navigator.clipboard.writeText(link)
      setNote({ tone: 'success', text: 'Link copied.' })
      return
    } catch {
      // ⚠️ The office server is plain http on a LAN address: not a secure context, so navigator.clipboard does not
      // exist there at all. The legacy copy command still works inside this click.
    }
    if (legacyCopy(link)) {
      setNote({ tone: 'success', text: 'Link copied.' })
    } else {
      setNote({ tone: 'warning', text: link }) // last resort: show it to copy by hand
    }
  }

  const duplicate = async () => {
    setBusy(true)
    setNote(null)
    try {
      const d = await duplicateRecord(project, collection, id)
      const children =
        collection === 'tests'
          ? ` with ${d.parametersCopied} ${d.parametersCopied === 1 ? 'parameter' : 'parameters'} and ${d.stepsCopied} design ${
              d.stepsCopied === 1 ? 'step' : 'steps'
            }`
          : ''
      const failed = d.parametersFailed + d.stepsFailed
      switch (d.result.kind) {
        case 'committed':
          setNote({
            tone: failed ? 'warning' : 'success',
            text: `Created “${d.name}”${children}.${failed ? ` ${failed} could not be copied - check the copy.` : ''}`,
          })
          onDuplicated?.(d.result.id)
          break
        case 'unknown':
          setNote({
            tone: 'warning',
            text: d.result.id
              ? `ALM answered with an error, but “${d.name}” exists${children}.`
              : `ALM answered with an error. “${d.name}” may or may not have been created - check the list before copying again.`,
          })
          onDuplicated?.(d.result.id)
          break
        case 'rejected':
          setNote({ tone: 'error', text: `ALM refused the copy: ${d.result.detail}` })
          break
        default:
          setNote({ tone: 'error', text: 'The copy was refused before it reached ALM.' })
      }
    } catch (err) {
      setNote({ tone: 'error', text: err instanceof ApiError ? err.message : 'The copy failed.' })
    } finally {
      setBusy(false)
    }
  }

  const items: MenuItem[] = []
  if (linkable) items.push({ label: 'Copy link', title: 'Copy a link to this record', onSelect: () => void copyLink() })
  if (writable && onDuplicated && DUPLICABLE.has(collection)) {
    items.push({
      label: busy ? 'Copying…' : 'Duplicate',
      title: 'Create a copy beside this one, named “… (copy)”',
      disabled: busy,
      onSelect: () => void duplicate(),
    })
  }
  if (onMove) items.push({ label: 'Move to…', title: 'Put it under another folder or parent', onSelect: onMove })
  if (onDelete) items.push({ label: 'Delete…', danger: true, onSelect: onDelete })

  return (
    <>
      <MenuButton label="More actions" icon={<MoreIcon />} items={items} className="detail-edit detail-more" />
      {note && (
        <span className={`detail-tool-note is-${note.tone}`} role="status">
          {note.text}
        </span>
      )}
    </>
  )
}

/** Copy through a hidden text area and the legacy copy command - works on http origins, inside a user gesture. */
function legacyCopy(text: string): boolean {
  const area = document.createElement('textarea')
  area.value = text
  area.setAttribute('readonly', '')
  area.style.position = 'fixed'
  area.style.opacity = '0'
  document.body.appendChild(area)
  area.select()
  try {
    return document.execCommand('copy')
  } catch {
    return false
  } finally {
    area.remove()
  }
}
