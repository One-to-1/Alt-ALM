import { useState } from 'react'
import { versionControl, type VcOperation, type WriteResult } from '../api/client.ts'
import { outcomeMessage } from './writeOutcome.ts'
import { vcField as first } from './versionControl.ts'

interface Props {
  project: string
  collection: string
  entityId: string
  values: Record<string, string[]>
  writable: boolean
  onChanged: () => void
}

/**
 * Check-out / check-in / undo for a version-controlled record (P6, #177), above its tabs.
 *
 * OpenText's reference: "Use check-out and check-in if versioning is enabled" before updating - so a checked-in
 * record is read-only here until it is checked out, and a check-in creates a new version (never overrides the last).
 *
 * ⚠️ Every Alt-ALM user is ALM's one API user, so ALM's "checked out by" names that account whoever pressed the
 * button, and any office user can check in or undo it. The bar says so.
 */
export function VersionControlBar({ project, collection, entityId, values, writable, onChanged }: Props) {
  const status = first(values, 'vc-status')
  const version = first(values, 'vc-version-number', 'vc-cur-ver')
  const by = first(values, 'check-out-user-name', 'vc-checkout-user-name', 'vc-user-name')
  const [comment, setComment] = useState('')
  const [busy, setBusy] = useState<VcOperation | null>(null)
  const [result, setResult] = useState<WriteResult | null>(null)
  const checkedOut = status === 'Checked_Out'

  async function run(op: VcOperation) {
    setBusy(op)
    setResult(null)
    try {
      const r = await versionControl(project, collection, entityId, op, comment)
      if (r.kind === 'committed' || (r.kind === 'unknown' && r.verified)) {
        setComment('')
        onChanged()
      } else {
        setResult(r)
      }
    } catch (e: unknown) {
      setResult({ kind: 'rejected', errorId: 'altalm.transport', detail: e instanceof Error ? e.message : 'Failed.' })
    } finally {
      setBusy(null)
    }
  }

  const message = result ? outcomeMessage(result) : null
  return (
    <div className="vc-bar" role="group" aria-label="Version control">
      <span className={`vc-status ${checkedOut ? 'vc-out' : 'vc-in'}`}>
        {checkedOut ? 'Checked out' : 'Checked in'}
        {version && <span className="vc-version"> · v{version}</span>}
        {checkedOut && by && <span className="vc-by" title="Every Alt-ALM user acts as ALM's one API user"> · by {by}</span>}
      </span>
      {writable && (
        <>
          <input
            className="field vc-comment"
            aria-label={checkedOut ? 'Check-in comment' : 'Check-out comment'}
            placeholder={checkedOut ? 'What changed (optional)' : 'Why (optional)'}
            value={comment}
            maxLength={500}
            disabled={busy !== null}
            onChange={(e) => setComment(e.target.value)}
          />
          {checkedOut ? (
            <>
              <button type="button" disabled={busy !== null} onClick={() => void run('check-in')}>
                {busy === 'check-in' ? 'Checking in…' : 'Check in'}
              </button>
              <button type="button" disabled={busy !== null} onClick={() => void run('undo-check-out')}
                title="Discard the changes made since check-out">
                {busy === 'undo-check-out' ? 'Undoing…' : 'Undo check-out'}
              </button>
            </>
          ) : (
            <button type="button" disabled={busy !== null} onClick={() => void run('check-out')}>
              {busy === 'check-out' ? 'Checking out…' : 'Check out to edit'}
            </button>
          )}
        </>
      )}
      {message && (
        <p className={`vc-message tone-${message.tone}`} role="status">
          <strong>{message.title}</strong> {message.body}
        </p>
      )}
    </div>
  )
}
