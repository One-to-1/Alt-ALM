import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { TreeRow } from '../api/client.ts'
import { TreeGrid } from './TreeGrid.tsx'

/**
 * Test Lab's tree carries the test sets under their folders (user report, 2026-12-04: "in test lab i dont see the test
 * instances" - the tree showed folders only, so no test set, and so no instance, was reachable from Tree view).
 * Invented folders and sets.
 */

function row(id: string, parentId: string, name: string, over: Partial<TreeRow> = {}): TreeRow {
  return { id, parentId, hasChildren: false, values: { id: [id], name: [name] }, error: null, ...over }
}

function stubTree(nodes: TreeRow[]) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      const path = String(url)
      const body = path.includes('/api/tree/roots')
        ? [{ collection: 'test-set-folders', root: { id: '0', name: 'Root', parentId: null, hasChildren: true }, error: null }]
        : {
            collection: 'test-set-folders',
            writable: true,
            columns: [{ name: 'id', label: 'Folder ID', type: 'NUMBER' }, { name: 'name', label: 'Name', type: 'STRING' }],
            parentIds: ['0'],
            nodes: path.includes('parentId=0') ? nodes : [],
            exact: true,
          }
      return { ok: true, status: 200, json: async () => body }
    }),
  )
}

// jsdom has no layout, so no scrollIntoView; the tree scrolls the selected row into view.
Element.prototype.scrollIntoView = () => {}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('TreeGrid with leaves', () => {
  // Folder 18 and test set 18 share an id: ids are per collection.
  const nodes = [
    row('18', '0', 'Regression', { hasChildren: false }),
    row('18', '0', 'Smoke set', { collection: 'test-sets' }),
  ]

  it('draws a folder and a test set with the same id as two rows; a childless folder is still a folder', async () => {
    stubTree(nodes)
    const { container } = render(
      <TreeGrid project="D/P" collection="test-set-folders" selectedId={null} onSelect={() => {}} />,
    )
    expect(await screen.findByText('Smoke set')).toBeTruthy()
    expect(screen.getByText('Regression')).toBeTruthy()
    // root + folder 18 + ALM's Unattached (probe 73)
    expect(container.querySelectorAll('.treegrid-icon.is-folder')).toHaveLength(3)
    expect(container.querySelectorAll('.treegrid-icon.is-leaf')).toHaveLength(1)
  })

  it('selecting a test set reports the leaf, and only the leaf is highlighted', async () => {
    stubTree(nodes)
    const onSelect = vi.fn()
    const { rerender } = render(
      <TreeGrid project="D/P" collection="test-set-folders" selectedId={null} onSelect={onSelect} />,
    )
    await userEvent.click(await screen.findByText('Smoke set'))
    expect(onSelect).toHaveBeenCalledWith(expect.objectContaining({ id: '18', collection: 'test-sets' }))

    rerender(
      <TreeGrid
        project="D/P"
        collection="test-set-folders"
        selectedId="18"
        selectedCollection="test-sets"
        onSelect={onSelect}
      />,
    )
    const selected = screen.getAllByRole('row').filter((r) => r.getAttribute('aria-selected') === 'true')
    expect(selected).toHaveLength(1)
    expect(selected[0].textContent).toContain('Smoke set')
  })

  it('double-clicking a test set does not scope the grid to it: only a folder is a scope', async () => {
    stubTree(nodes)
    const onOpenInGrid = vi.fn()
    render(
      <TreeGrid
        project="D/P"
        collection="test-set-folders"
        selectedId={null}
        onSelect={() => {}}
        onOpenInGrid={onOpenInGrid}
      />,
    )
    await userEvent.dblClick(await screen.findByText('Smoke set'))
    expect(onOpenInGrid).not.toHaveBeenCalled()
    await userEvent.dblClick(screen.getByText('Regression'))
    expect(onOpenInGrid).toHaveBeenCalledTimes(1)
    expect(onOpenInGrid.mock.calls[0][0]).toMatchObject({ id: '18' })
    expect(onOpenInGrid.mock.calls[0][0].collection).toBeFalsy()
  })

  it('a test set does not show its own id under the folder-id column', async () => {
    stubTree([row('505', '0', 'Nightly', { collection: 'test-sets' })])
    render(<TreeGrid project="D/P" collection="test-set-folders" selectedId={null} onSelect={() => {}} />)
    await screen.findByText('Nightly')
    expect(screen.queryByText('505')).toBeNull()
  })
})

describe("ALM's Unattached (probe 73)", () => {
  function stubWithUnattached(collection: string) {
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        const path = String(url)
        calls.push(path)
        const body = path.includes('/api/tree/roots')
          ? [{ collection, root: { id: '0', name: 'Root', parentId: null, hasChildren: true }, error: null }]
          : {
              collection,
              writable: true,
              columns: [{ name: 'name', label: 'Name', type: 'STRING' }],
              parentIds: [],
              nodes: path.includes('parentId=0')
                ? [row('5', '0', 'Regression')]
                : path.includes('parentId=-2')
                  ? [row('701', '-2', 'Orphaned set', { collection: 'test-sets' })]
                  : [],
              exact: true,
            }
        return { ok: true, status: 200, json: async () => body }
      }),
    )
    return calls
  }

  it('Test Lab draws Unattached after the folders, and it expands to the sets filed at -2', async () => {
    const calls = stubWithUnattached('test-set-folders')
    const onSelect = vi.fn()
    render(<TreeGrid project="D/P" collection="test-set-folders" selectedId={null} onSelect={onSelect} />)
    await screen.findByText('Regression')
    const names = [...document.querySelectorAll('tbody tr')].map((tr) => tr.textContent ?? '')
    expect(names.findIndex((t) => t.includes('Unattached'))).toBeGreaterThan(names.findIndex((t) => t.includes('Regression')))
    await userEvent.click(screen.getByText('Unattached'))
    expect(onSelect).toHaveBeenCalledWith(expect.objectContaining({ id: '-2' }))
    expect(await screen.findByText('Orphaned set')).toBeTruthy()
    expect(calls.some((c) => c.includes('/rows?') && c.includes('parentId=-2'))).toBe(true)
  })

  it('Test Plan draws it with no expander (its tests open in the grid); requirements have none', async () => {
    stubWithUnattached('test-folders')
    const { unmount } = render(<TreeGrid project="D/P" collection="test-folders" selectedId={null} onSelect={() => {}} />)
    expect(await screen.findByText('Unattached')).toBeTruthy()
    unmount()
    stubWithUnattached('requirements')
    render(<TreeGrid project="D/P" collection="requirements" selectedId={null} onSelect={() => {}} />)
    await screen.findByText('Regression')
    expect(screen.queryByText('Unattached')).toBeNull()
  })
})

