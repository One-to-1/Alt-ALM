import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { ReleasePanel } from './ReleasePanel.tsx'
import { releaseWindowProblem } from './releaseDates.ts'

/** A release's plan (P3): cycles, and cycle/milestone creation inside the release window (probe 43). */

const RELEASE = { 'start-date': ['2027-01-01'], 'end-date': ['2027-03-31'], 'milestones-count': ['2'] }

type Call = { url: string; method: string; body: unknown }

function serve() {
  const calls: Call[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET'
      calls.push({ url, method, body: init?.body ? JSON.parse(init.body as string) : undefined })
      let json: unknown = {}
      let status = 200
      if (url.startsWith('/api/grid/release-cycles'))
        json = {
          rows: [{ id: '7', values: { name: ['Sprint 1'], 'start-date': ['2027-01-01'], 'end-date': ['2027-01-14'] },
            childCount: 0, error: null }],
          columns: [],
          writable: true,
          page: {},
        }
      else if (url.startsWith('/api/groups/test-sets/assign-rcyc'))
        json = [
          { value: '7', label: 'Sprint 1', size: 3, expression: '', drill: '7', children: [] },
          { value: '', label: '(none)', size: 2, expression: '', drill: '""', children: [] },
        ]
      else if (method === 'POST') {
        json = { outcome: 'COMMITTED', id: '8' }
        status = 201
      }
      return { ok: true, status, json: async () => json }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('releaseWindowProblem', () => {
  it('is inclusive at both bounds, as ALM is (probe 43)', () => {
    expect(releaseWindowProblem('2027-01-01', '2027-03-31', '2027-01-01', '2027-03-31')).toBeNull()
    expect(releaseWindowProblem('2027-02-01', '2027-02-01', '2027-01-01', '2027-03-31')).toBeNull()
  })

  it('names what is wrong: outside the window, inverted, missing, malformed', () => {
    expect(releaseWindowProblem('2026-12-31', '2027-01-10', '2027-01-01', '2027-03-31')).toContain('starts before')
    expect(releaseWindowProblem('2027-01-01', '2027-04-01', '2027-01-01', '2027-03-31')).toContain('ends after')
    expect(releaseWindowProblem('2027-02-10', '2027-02-01', '2027-01-01', '2027-03-31')).toContain('after the end')
    expect(releaseWindowProblem('', '2027-02-01', '', '')).toContain('required')
    expect(releaseWindowProblem('01/02/2027', '2027-02-01', '', '')).toContain('yyyy-mm-dd')
  })
})

describe('ReleasePanel', () => {
  it('lists the release’s cycles (parent-id = the release) and its milestone count', async () => {
    const calls = serve()
    render(<ReleasePanel project="D/P" entityId="1019" values={RELEASE} writable onChanged={() => {}} />)
    await screen.findByRole('cell', { name: 'Sprint 1' })
    expect(screen.getByText(/2 milestones/)).toBeTruthy()
    expect(calls[0].url).toContain('filter=parent-id%3A1019')
    // test sets targeting each cycle: one group-by on assign-rcyc (#61)
    expect(await screen.findByText('3')).toBeTruthy()
  })

  it('a date outside the window disables Add and says why; nothing is sent', async () => {
    const calls = serve()
    render(<ReleasePanel project="D/P" entityId="1019" values={RELEASE} writable onChanged={() => {}} />)
    await screen.findByRole('cell', { name: 'Sprint 1' })
    await userEvent.type(screen.getByLabelText('Name'), 'Late')
    const end = screen.getByLabelText('End')
    await userEvent.clear(end)
    await userEvent.type(end, '2027-04-15')
    expect(screen.getByText(/ends after the release/)).toBeTruthy()
    expect((screen.getByRole('button', { name: 'Add cycle' }) as HTMLButtonElement).disabled).toBe(true)
    expect(calls.some((c) => c.method === 'POST')).toBe(false)
  })

  it('a milestone is one POST to milestones with the release as parent and both dates', async () => {
    const calls = serve()
    const onChanged = vi.fn()
    render(<ReleasePanel project="D/P" entityId="1019" values={RELEASE} writable onChanged={onChanged} />)
    await screen.findByRole('cell', { name: 'Sprint 1' })
    await userEvent.selectOptions(screen.getByLabelText('What to add'), 'milestones')
    await userEvent.type(screen.getByLabelText('Name'), 'Code freeze')
    await userEvent.click(screen.getByRole('button', { name: 'Add milestone' }))
    await waitFor(() => expect(onChanged).toHaveBeenCalled())
    const post = calls.find((c) => c.method === 'POST')!
    expect(post.url).toContain('/api/records/milestones')
    expect(post.body).toEqual({
      fields: { name: 'Code freeze', 'parent-id': '1019', 'start-date': '2027-01-01', 'end-date': '2027-03-31' },
    })
  })

  it('read-only: no form', async () => {
    serve()
    render(<ReleasePanel project="D/P" entityId="1019" values={RELEASE} writable={false} onChanged={() => {}} />)
    await screen.findByRole('cell', { name: 'Sprint 1' })
    expect(screen.queryByRole('form')).toBeNull()
    expect(screen.queryByLabelText('Name')).toBeNull()
  })
})
