import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { FolderInstances } from '../api/client.ts'
import { FolderInstancesPanel } from './FolderInstancesPanel.tsx'

/** A Test Lab folder's instances (user, 2026-12-04) - invented sets and instances. */

function stub(body: FolderInstances | { status: number; detail: string }) {
  const fetchMock = vi.fn(async (_url: string) =>
    'status' in body && 'detail' in body
      ? { ok: false, status: body.status, json: async () => ({ error: 'too-large', detail: body.detail }) }
      : { ok: true, status: 200, json: async () => body },
  )
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

const DATA: FolderInstances = {
  folderId: '10',
  folders: 3,
  testSets: [
    { id: '502', name: 'A set', folderId: '12' },
    { id: '501', name: 'B set', folderId: '10' },
  ],
  instances: [
    { id: '3', name: 'alpha [1]', status: 'Failed', execDate: '2026-12-02', testSetId: '502', testId: '9' },
    { id: '2', name: 'beta [1]', status: 'Passed', execDate: '', testSetId: '502', testId: '8' },
    { id: '1', name: 'zeta [1]', status: 'Failed', execDate: '', testSetId: '501', testId: '7' },
  ],
  truncated: false,
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('FolderInstancesPanel', () => {
  it('lists every instance under the folder with its test set, and says how far it looked', async () => {
    const fetchMock = stub(DATA)
    render(<FolderInstancesPanel project="D/P" folderId="10" onNavigate={() => {}} />)
    expect(await screen.findByText(/3 instances in 2 test sets, across 3 folders/)).toBeTruthy()
    expect(screen.getAllByRole('row')).toHaveLength(4)
    expect(screen.getAllByText('A set')).toHaveLength(2)
    expect(String(fetchMock.mock.calls[0][0])).toContain('/api/testlab/folders/10/instances?project=D%2FP')
  })

  it('a status count filters the list to that status', async () => {
    stub(DATA)
    render(<FolderInstancesPanel project="D/P" folderId="10" onNavigate={() => {}} />)
    await screen.findByText(/3 instances/)
    const failed = screen.getAllByRole('button').find((b) => b.textContent?.startsWith('Failed'))!
    await userEvent.click(failed)
    expect(screen.queryByText('beta [1]')).toBeNull()
    expect(screen.getByText('alpha [1]')).toBeTruthy()
    expect(screen.getByText('zeta [1]')).toBeTruthy()
  })

  it('opens an instance and its test set as themselves', async () => {
    stub(DATA)
    const onNavigate = vi.fn()
    render(<FolderInstancesPanel project="D/P" folderId="10" onNavigate={onNavigate} />)
    await userEvent.click(await screen.findByText('zeta [1]'))
    expect(onNavigate).toHaveBeenLastCalledWith(expect.objectContaining({ collection: 'test-instances', id: '1' }))
    await userEvent.click(screen.getByText('B set'))
    expect(onNavigate).toHaveBeenLastCalledWith(expect.objectContaining({ collection: 'test-sets', id: '501' }))
  })

  it('a folder too big for one view says so instead of showing part of it as all of it', async () => {
    stub({ status: 422, detail: 'This folder holds more test instances than one view reads (5000).' })
    render(<FolderInstancesPanel project="D/P" folderId="10" onNavigate={() => {}} />)
    expect((await screen.findByRole('alert')).textContent).toMatch(/more test instances than one view reads/)
  })
})
