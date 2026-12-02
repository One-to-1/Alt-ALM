import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { VersionControlBar } from './VersionControlBar.tsx'
import { isVersioned, vcCheckedIn } from './versionControl.ts'

/** P6 #177: check-out / check-in / undo, driven the way a user drives it. Values invented. */

const IN = { 'vc-status': ['Checked_In'], 'vc-version-number': ['3'] }
const OUT = { 'vc-status': ['Checked_Out'], 'vc-version-number': ['3'], 'check-out-user-name': ['api_user'] }

function respondWith(status: number, body: unknown) {
  const fetchMock = vi.fn().mockResolvedValue({ ok: status >= 200 && status < 300, status, json: async () => body })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function bar(values: Record<string, string[]>, onChanged = vi.fn()) {
  render(<VersionControlBar project="D/P" collection="tests" entityId="57" values={values} writable onChanged={onChanged} />)
  return onChanged
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('version-control state', () => {
  it('reads versioned and checked-in from vc-status alone', () => {
    expect(isVersioned({})).toBe(false)
    expect(isVersioned({ 'vc-status': [] })).toBe(false)
    expect(vcCheckedIn(IN)).toBe(true)
    expect(vcCheckedIn(OUT)).toBe(false)
  })
})

describe('VersionControlBar', () => {
  it('a checked-in record offers only check-out, and sends the comment with it', async () => {
    const fetchMock = respondWith(200, { outcome: 'COMMITTED', id: '57', retried: false })
    const onChanged = bar(IN)
    expect(screen.getByText(/Checked in/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Check in' })).toBeNull()
    fireEvent.change(screen.getByLabelText('Check-out comment'), { target: { value: 'fix step 2' } })
    fireEvent.click(screen.getByRole('button', { name: 'Check out to edit' }))

    await waitFor(() => expect(onChanged).toHaveBeenCalled())
    expect(fetchMock.mock.calls[0][0]).toContain('/api/records/tests/57/versions/check-out')
    expect(JSON.parse(fetchMock.mock.calls[0][1].body)).toEqual({ comment: 'fix step 2' })
  })

  it('a checked-out record offers check-in and undo, and says who ALM thinks has it', () => {
    bar(OUT)
    expect(screen.getByText(/by api_user/)).toBeTruthy()
    expect(screen.getByRole('button', { name: 'Check in' })).toBeTruthy()
    expect(screen.getByRole('button', { name: /Undo check-out/ })).toBeTruthy()
    expect(screen.queryByRole('button', { name: 'Check out to edit' })).toBeNull()
  })

  it('an unverified unknown outcome is shown, not treated as done', async () => {
    respondWith(502, { outcome: 'UNKNOWN', id: null, verified: false, retried: false, errorId: '', detail: 'unknown' })
    const onChanged = bar(OUT)
    fireEvent.click(screen.getByRole('button', { name: 'Check in' }))
    await waitFor(() => expect(screen.getByRole('status')).toBeTruthy())
    expect(onChanged).not.toHaveBeenCalled()
  })
})
