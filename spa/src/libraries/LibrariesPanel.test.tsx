import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { LibrariesPanel } from './LibrariesPanel.tsx'
import { partRoot, stateLabel } from './libraries.ts'

/** Libraries (P7d, probe 71) - invented names, users and dates. */

const part = (over: Record<string, unknown>) => ({
  id: '1', name: 'Content', table: 'ALL_LISTS', rootId: '45', kind: 'Test Plan folder', collection: 'test-folders',
  rootName: 'Regression', recognised: true, ...over,
})

const VIEW = {
  folders: [{ id: '1', name: 'Libraries', parentId: '-1' }],
  libraries: [
    {
      id: '10', name: 'Release 1', folderId: '1', description: 'Frozen scope', createdBy: 'qa', created: '2026-12-08',
      parts: [part({})],
      baselines: [
        { id: '7', name: 'Sprint 1', state: 'CAPTURED', repositoryCaptured: true, description: null, createdBy: 'qa', created: '2026-12-08 02:42:04' },
        { id: '8', name: 'Sprint 2', state: 'FAILED', repositoryCaptured: false, description: null, createdBy: 'qa', created: null },
      ],
    },
    {
      id: '11', name: 'Old shape', folderId: '1', description: null, createdBy: null, created: null,
      parts: [part({ id: '2', table: 'TestFolder', kind: null, collection: null, rootName: null, recognised: false })],
      baselines: [],
    },
  ],
}

function serve(response: { status: number; body: unknown } = { status: 200, body: VIEW }) {
  const calls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      calls.push(url)
      return { ok: response.status === 200, status: response.status, json: async () => response.body }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('LibrariesPanel', () => {
  it('lists libraries under their folder; a chosen one shows its content and its baselines in words', async () => {
    const calls = serve()
    render(<LibrariesPanel project="D/P" />)
    await userEvent.click(await screen.findByRole('button', { name: /Release 1/ }))

    expect(calls).toEqual(['/api/libraries?project=D%2FP'])
    expect(screen.getByRole('heading', { name: 'Release 1' })).toBeTruthy()
    expect(screen.getByRole('row', { name: /Content/ }).textContent).toContain('Test Plan folder “Regression” (#45)')
    const captured = screen.getByRole('row', { name: /Sprint 1/ })
    expect(within(captured).getByText('Captured').className).toContain('badge-yes')
    expect(within(screen.getByRole('row', { name: /Sprint 2/ })).getByText('Capture failed')).toBeTruthy()
    expect(screen.queryByRole('note')).toBeNull()
  })

  it('a part ALM cannot baseline is shown as stored, and said so', async () => {
    serve()
    render(<LibrariesPanel project="D/P" />)
    await userEvent.click(await screen.findByRole('button', { name: /Old shape/ }))
    expect(screen.getByRole('row', { name: /Content/ }).textContent).toContain('TestFolder #45')
    expect(screen.getByRole('note').textContent).toContain('“TestFolder”')
    expect(screen.getByText('No baseline has been taken of this library.')).toBeTruthy()
  })

  it('a server without the add-on says so, in the server’s words', async () => {
    serve({ status: 503, body: { error: 'needs-ota-sidecar', detail: 'this server does not run the Windows add-on.' } })
    render(<LibrariesPanel project="D/P" />)
    expect(await screen.findByText(/does not run the Windows add-on/)).toBeTruthy()
  })

  it('a project with no libraries says so', async () => {
    serve({ status: 200, body: { folders: [], libraries: [] } })
    render(<LibrariesPanel project="D/P" />)
    expect(await screen.findByText('This project has no libraries.')).toBeTruthy()
  })
})

describe('library helpers', () => {
  it('names a part root by what is known, and an unknown capture state as unknown', () => {
    expect(partRoot(part({ rootName: null }))).toBe('Test Plan folder #45')
    expect(partRoot(part({ recognised: false, table: null, rootId: null }))).toBe('Unknown table no root')
    expect(stateLabel(null)).toEqual({ label: 'Unknown', tone: 'neutral' })
    expect(stateLabel('CAPTURING').label).toBe('Capturing')
  })
})
