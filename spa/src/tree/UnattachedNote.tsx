import { unattachedHolds } from './unattached.ts'
import './UnattachedNote.css'

/**
 * What the detail pane shows for ALM's "Unattached" node (probe 73): it is not a record, so there is nothing to open -
 * only what it is, and the way to see and rehome what it holds.
 */
export function UnattachedNote({ collection, onList }: { collection: string; onList?: () => void }) {
  const holds = unattachedHolds(collection)
  return (
    <section className="unattached-note" aria-labelledby="unattached-note-title">
      <h2 id="unattached-note-title">Unattached</h2>
      <p>
        ALM keeps {holds} here when their folder was deleted without them. It is not a folder: it cannot be renamed,
        and nothing can be created in it.
      </p>
      <p>To put one back in a folder, open it and choose More actions → Move to….</p>
      {onList && (
        <button type="button" onClick={onList}>
          List the unattached {holds}
        </button>
      )}
    </section>
  )
}
