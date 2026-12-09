import { useEffect, useState } from 'react'
import type { TreeNode, WriteResult } from '../api/client.ts'
import { ApiError, fetchTreeChildren, fetchTreeRoots, updateRecord } from '../api/client.ts'
import { recordNoun } from '../shell/nouns.ts'
import { moveTree } from './move.ts'
import { outcomeMessage } from './writeOutcome.ts'
import './RecordEditor.css'
import './MoveRecord.css'

interface Props {
  project: string
  collection: string
  id: string
  /** The record's own name, so the panel names what is about to move. */
  name: string
  /** Its parent now, when the row carries one: the baseline for the write and the node marked "current". */
  currentParentId: string | null
  /** Called once the move is known to have landed - or may have (an unknown outcome): the list must re-read. */
  onMoved: () => void
  onCancel: () => void
}

/**
 * "Move to…" (gap list; probe 72): pick a new parent from the record's own tree and send ONE `parent-id` update.
 *
 * ALM moves the subtree with it, and refuses a move under the record's own descendant with a 500 that commits nothing
 * (now a known refusal, so it arrives here as `rejected`). The record itself is left out of the picker when it is a
 * node of the same tree, so its descendants cannot be reached from here in the first place.
 *
 * The write carries the current parent as its baseline, so a record someone else moved in the meantime comes back as
 * a conflict rather than being moved again from a place it no longer is.
 */
export function MoveRecord({ project, collection, id, name, currentParentId, onMoved, onCancel }: Props) {
  const tree = moveTree(collection)
  const [root, setRoot] = useState<TreeNode | null>(null)
  const [kids, setKids] = useState<Record<string, TreeNode[]>>({})
  const [open, setOpen] = useState<Record<string, boolean>>({})
  const [error, setError] = useState<string | null>(null)
  const [target, setTarget] = useState<TreeNode | null>(null)
  const [moving, setMoving] = useState(false)
  const [result, setResult] = useState<WriteResult | null>(null)

  async function load(parentId: string) {
    if (!tree) return
    try {
      const c = await fetchTreeChildren(project, tree, parentId)
      setKids((k) => ({ ...k, [parentId]: placesFor(c.nodes, tree, collection, id) }))
    } catch (err) {
      setError(readError(err))
    }
  }

  useEffect(() => {
    if (!tree) return
    let cancelled = false
    ;(async () => {
      try {
        const roots = await fetchTreeRoots(project)
        const r = roots.find((x) => x.collection === tree)
        if (!r?.root) {
          if (!cancelled) setError(r?.error ?? 'This project’s folder tree could not be found.')
          return
        }
        const top = r.root
        const c = await fetchTreeChildren(project, tree, top.id)
        if (cancelled) return
        setRoot(top)
        setOpen({ [top.id]: true })
        setKids({ [top.id]: placesFor(c.nodes, tree, collection, id) })
      } catch (err) {
        if (!cancelled) setError(readError(err))
      }
    })()
    return () => {
      cancelled = true
    }
  }, [project, tree, collection, id])

  function toggle(node: TreeNode) {
    const next = !open[node.id]
    setOpen((o) => ({ ...o, [node.id]: next }))
    if (next && !kids[node.id]) void load(node.id)
  }

  async function move() {
    if (!target) return
    setMoving(true)
    setResult(null)
    try {
      const outcome = await updateRecord(
        project,
        collection,
        id,
        { 'parent-id': target.id },
        currentParentId ? { 'parent-id': currentParentId } : undefined,
      )
      setResult(outcome)
      if (outcome.kind === 'committed') onMoved()
    } catch (err) {
      setResult({
        kind: 'rejected',
        errorId: 'altalm.transport',
        detail: err instanceof Error ? err.message : 'The record could not be moved.',
      })
    } finally {
      setMoving(false)
    }
  }

  const message = result && result.kind !== 'committed' ? outcomeMessage(result) : null

  function act(action: string) {
    if (action === 'reload' || action === 'reloadAndReapply') onMoved()
    else if (action === 'retry') void move()
    else {
      setResult(null)
      onCancel()
    }
  }

  const node = (n: TreeNode): React.ReactNode => {
    const current = n.id === currentParentId
    const children = kids[n.id]
    return (
      <li key={n.id} role="treeitem" aria-expanded={n.hasChildren ? !!open[n.id] : undefined}
          aria-selected={target?.id === n.id}>
        <div className="move-record-node">
          <button
            type="button"
            className="move-record-toggle"
            disabled={!n.hasChildren}
            aria-label={open[n.id] ? `Collapse ${n.name}` : `Expand ${n.name}`}
            onClick={() => toggle(n)}
          >
            {open[n.id] ? '▾' : '▸'}
          </button>
          <button
            type="button"
            className="move-record-pick"
            aria-pressed={target?.id === n.id}
            disabled={current}
            onClick={() => setTarget(n)}
          >
            {n.name || `#${n.id}`}
            {current && ' (where it is now)'}
          </button>
        </div>
        {open[n.id] && children && children.length > 0 && <ul role="group">{children.map(node)}</ul>}
        {open[n.id] && !children && n.hasChildren && <p className="move-record-hint">Loading…</p>}
      </li>
    )
  }

  if (!tree) return null
  const noun = recordNoun(collection)

  return (
    <div className="move-record" role="dialog" aria-labelledby="move-record-title">
      {message ? (
        <div className={`record-editor-banner tone-${message.tone}`} role="status">
          <strong>{message.title}</strong>
          <p>{message.body}</p>
          <div className="record-editor-banner-actions">
            {message.actions.map((action) => (
              <button type="button" key={action} onClick={() => act(action)}>
                {action === 'reload' || action === 'reloadAndReapply'
                  ? 'Reload the list'
                  : action === 'retry'
                    ? 'Try again'
                    : 'Close'}
              </button>
            ))}
          </div>
        </div>
      ) : (
        <>
          <h3 className="move-record-title" id="move-record-title">
            Move this {noun}
          </h3>
          <p className="move-record-hint">
            Choose where <strong>{name}</strong> goes. Everything filed under it moves with it.
          </p>
          {error ? (
            <p className="move-record-hint" role="alert">
              {error}
            </p>
          ) : !root ? (
            <p className="move-record-hint" role="status">
              Loading the folders…
            </p>
          ) : (
            <div className="move-record-tree">
              <ul role="tree" aria-label={`New place for this ${noun}`}>
                {node(root)}
              </ul>
            </div>
          )}
          <div className="move-record-actions">
            <button
              type="button"
              className="move-record-confirm"
              disabled={!target || moving}
              onClick={() => void move()}
            >
              {moving ? 'Moving…' : target ? `Move to “${target.name || `#${target.id}`}”` : 'Move'}
            </button>
            <button type="button" onClick={onCancel} disabled={moving}>
              Cancel
            </button>
          </div>
        </>
      )}
    </div>
  )
}

/** The record itself is no place to move it - and leaving it out hides its whole subtree from the picker too. */
function placesFor(nodes: TreeNode[], tree: string, collection: string, id: string): TreeNode[] {
  return nodes.filter((n) => !(tree === collection && n.id === id))
}

function readError(err: unknown): string {
  return err instanceof ApiError ? (err.detail ?? err.message) : 'The folders could not be read.'
}
