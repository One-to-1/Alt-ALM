/**
 * Which tree a record can be moved within (probe 72, 2026-12-09): a PUT of `parent-id` reparents a test, a test
 * folder, a requirement, a test set and a test-set folder, and the moved node's subtree comes with it. The key is the
 * record's collection, the value the tree its new parent is picked from - a test's parent is a test FOLDER.
 *
 * Not offered: defects and releases-side records have no folder this probe moved; resources were not probed.
 */
const MOVE_TREE: Readonly<Record<string, string>> = {
  tests: 'test-folders',
  'test-folders': 'test-folders',
  requirements: 'requirements',
  'test-sets': 'test-set-folders',
  'test-set-folders': 'test-set-folders',
}

export function moveTree(collection: string): string | null {
  return MOVE_TREE[collection] ?? null
}
