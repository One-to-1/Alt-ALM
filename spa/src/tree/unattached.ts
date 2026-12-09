import type { TreeRow } from '../api/client.ts'

/**
 * ALM's "Unattached" (probe 73, 2026-12-09): deleting a test folder or test-set folder WITHOUT force-delete-children
 * removes the folder and re-parents what was in it to `parent-id` -2. No folder row has that id (`GET .../-2` is 404),
 * so it is a sentinel, not a node - and the trees never showed those records at all. ALM's own Test Plan and Test Lab
 * trees list them under an "Unattached" folder; Alt-ALM draws the same node, synthesised, beside the root's children.
 *
 * ⚠️ It is not a record: it has no detail to open, nothing may be created in it, and it is never a move target (the
 * move picker reads `/children`, which never carries it).
 */
export const UNATTACHED_ID = '-2'

/** The trees whose deleted folders leave records at -2, and whether the tree itself draws those records as rows. */
const TREES: Readonly<Record<string, { leaves: boolean; holds: string }>> = {
  // Test Lab's tree draws test sets as leaves, so the node expands to them.
  'test-set-folders': { leaves: true, holds: 'test sets' },
  // Test Plan's tree draws folders only; its tests are listed by opening the folder in the grid.
  'test-folders': { leaves: false, holds: 'tests' },
}

export function hasUnattached(collection: string): boolean {
  return collection in TREES
}

export function isUnattached(collection: string | null | undefined, id: string | null | undefined): boolean {
  return !!collection && hasUnattached(collection) && id === UNATTACHED_ID
}

/** What the node holds, in words ("tests", "test sets"). */
export function unattachedHolds(collection: string): string {
  return TREES[collection]?.holds ?? 'records'
}

/** The synthetic node, filed under the tree's root. */
export function unattachedRow(collection: string, rootId: string): TreeRow | null {
  const tree = TREES[collection]
  if (!tree) return null
  return {
    id: UNATTACHED_ID,
    parentId: rootId,
    hasChildren: tree.leaves,
    values: { id: [UNATTACHED_ID], name: ['Unattached'] },
    error: null,
  }
}
