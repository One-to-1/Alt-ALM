import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MoveRecord } from './MoveRecord.tsx'
import { moveTree } from './move.ts'

/** "Move to…" (probe 72): one parent-id update, baselined on the parent the record has now. Invented names. */

const ROOTS = [
  { collection: 'requirements', root: { id: '0', name: 'Requirements', parentId: null, hasChildren: true }, error: null },
  { collection: 'test-folders', root: { id: '2', name: 'Subject', parentId: null, hasChildren: true }, error: null },
]

const node = (id: string, name: string, hasChildren = false) => ({ id, name, parentId: null, hasChildren })

const CHILDREN: Record<string, unknown[]> = {
  '2': [node('10', 'Regression', true), node('11', 'Smoke')],
  '10': [node('12', 'Nightly')],
}

function serve(write: { status: number; body: unknown } = { status: 200, body: { outcome: 'COMMITTED', id: '67', retried: false } }) {
  const calls: { url: string; init?: RequestInit }[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init })
      const json = (body: unknown, status = 200) => ({ ok: status < 300, status, json: async () => body })
      if (url.startsWith('/api/tree/roots')) return json(ROOTS)
      const m = url.match(/^\/api\/tree\/([^/]+)\/children\?.*parentId=(\d+)/)
      if (m) return json({ collection: m[1], parentIds: [m[2]], nodes: CHILDREN[m[2]] ?? [], exact: true })
      return json(write.body, write.status)
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const PROPS = { project: 'D/P', collection: 'tests', id: '67', name: 'Login works', currentParentId: '11' }

describe('MoveRecord', () => {
  it('moves a test to the folder picked, with the current parent as the baseline', async () => {
    const calls = serve()
    const onMoved = vi.fn()
    render(<MoveRecord {...PROPS} onMoved={onMoved} onCancel={() => {}} />)

    const here = await screen.findByRole('button', { name: /Smoke \(where it is now\)/ })
    expect((here as HTMLButtonElement).disabled).toBe(true)
    await userEvent.click(screen.getByRole('button', { name: 'Expand Regression' }))
    await userEvent.click(await screen.findByRole('button', { name: 'Nightly' }))
    await userEvent.click(screen.getByRole('button', { name: 'Move to “Nightly”' }))

    const put = calls.find((c) => c.init?.method === 'PUT')
    expect(put?.url).toBe('/api/records/tests/67?project=D%2FP')
    expect(JSON.parse(String(put?.init?.body))).toEqual({
      fields: { 'parent-id': '12' },
      expectedValues: { 'parent-id': '11' },
    })
    expect(onMoved).toHaveBeenCalledTimes(1)
  })

  it('a folder is not offered as a place to move itself (nor, so, anything under it)', async () => {
    serve()
    render(<MoveRecord {...PROPS} collection="test-folders" id="10" currentParentId="2" onMoved={() => {}} onCancel={() => {}} />)
    expect(await screen.findByRole('button', { name: 'Smoke' })).toBeTruthy()
    expect(screen.queryByRole('button', { name: /Regression/ })).toBeNull()
  })

  it("shows ALM's refusal of a move under the record's own child, and does not report a move", async () => {
    serve({
      status: 400,
      body: {
        outcome: 'REJECTED', id: null, verified: false, retried: false, errorId: 'qccore.general-error',
        detail: 'A parent item cannot be placed under one of its sub-items.', problems: [],
      },
    })
    const onMoved = vi.fn()
    render(<MoveRecord {...PROPS} onMoved={onMoved} onCancel={() => {}} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Regression' }))
    await userEvent.click(screen.getByRole('button', { name: 'Move to “Regression”' }))
    expect((await screen.findByRole('status')).textContent).toContain('cannot be placed under one of its sub-items')
    expect(onMoved).not.toHaveBeenCalled()
  })

  it('an unknown outcome offers a reload, never a retry', async () => {
    serve({ status: 502, body: { outcome: 'UNKNOWN', id: null, verified: false, detail: 'ALM 500' } })
    const onMoved = vi.fn()
    render(<MoveRecord {...PROPS} onMoved={onMoved} onCancel={() => {}} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Regression' }))
    await userEvent.click(screen.getByRole('button', { name: 'Move to “Regression”' }))
    await screen.findByRole('button', { name: 'Reload the list' })
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: 'Reload the list' }))
    expect(onMoved).toHaveBeenCalledTimes(1)
  })

  it('only the trees probe 72 moved in are offered', () => {
    expect(moveTree('tests')).toBe('test-folders')
    expect(moveTree('test-sets')).toBe('test-set-folders')
    expect(moveTree('requirements')).toBe('requirements')
    expect(moveTree('defects')).toBeNull()
    expect(moveTree('releases')).toBeNull()
  })
})
