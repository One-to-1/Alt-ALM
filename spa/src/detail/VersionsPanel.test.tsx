import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import { VersionsPanel } from './VersionsPanel.tsx'

/** P6 #174: the read-only Versions tab. Values are invented; the shape is a VC project's (2026-12-02). */

function respondWith(body: unknown) {
  const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, json: async () => body })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('VersionsPanel', () => {
  it('lists the versions it is given, in order, and offers no check-out or check-in', async () => {
    const fetchMock = respondWith([
      { number: '3', date: '2026-03-01', time: '10:00:00', user: 'bob', comments: 'tightened step 2', status: 'Checked_In' },
      { number: '2', date: '2026-02-01', time: '09:00:00', user: 'alice', comments: '', status: 'Checked_In' },
    ])
    render(<VersionsPanel project="D/P" collection="tests" entityId="57" />)

    await waitFor(() => expect(screen.getAllByRole('row')).toHaveLength(3))
    expect(fetchMock.mock.calls[0][0]).toContain('/api/versions/tests/57')
    const rows = screen.getAllByRole('row').slice(1).map((r) => r.textContent)
    expect(rows[0]).toContain('tightened step 2')
    expect(rows[0]).toContain('Checked In')
    expect(rows[1]).toContain('—')
    expect(screen.queryByRole('button', { name: /check (out|in)/i })).toBeNull()
  })

  it('a record never checked in says so', async () => {
    respondWith([])
    render(<VersionsPanel project="D/P" collection="tests" entityId="57" />)
    await waitFor(() => expect(screen.getByText('No versions yet')).toBeTruthy())
  })
})
