import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { TestSetPanel } from './TestSetPanel.tsx'

/** A test set's Execution Grid (P3): its instances, and adding tests one request each. */

const row = (id: string, values: Record<string, string>) => ({
  id,
  values: Object.fromEntries(Object.entries(values).map(([k, v]) => [k, [v]])),
  childCount: 0,
  error: null,
})

type Call = { url: string; method: string; body: unknown }

function serve(instances = [row('12', { name: 'Login [1]', status: 'Failed', 'test-id': '44', 'exec-date': '2026-12-02' })]) {
  const calls: Call[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET'
      calls.push({ url, method, body: init?.body ? JSON.parse(init.body as string) : undefined })
      let json: unknown = {}
      let status = 200
      if (url.startsWith('/api/grid/test-instances')) json = { rows: instances, columns: [], writable: true, page: {} }
      else if (url.startsWith('/api/grid/tests'))
        json = {
          rows: [row('44', { name: 'Login', 'subtype-id': 'MANUAL' }), row('45', { name: 'Logout', 'subtype-id': 'MANUAL' })],
          columns: [],
          writable: true,
          page: {},
        }
      else if (method === 'POST') {
        json = { outcome: 'COMMITTED', id: '13' }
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

describe('TestSetPanel', () => {
  it('lists the set’s instances, scoped by cycle-id (the test set), with status in words', async () => {
    const calls = serve()
    render(<TestSetPanel project="D/P" entityId="501" writable onNavigate={() => {}} onChanged={() => {}} />)
    await screen.findByRole('button', { name: 'Login [1]' })
    expect(screen.getByText('Failed')).toBeTruthy()
    expect(calls[0].url).toContain('filter=cycle-id%3A501')
  })

  it('opening an instance navigates to it', async () => {
    serve()
    const onNavigate = vi.fn()
    render(<TestSetPanel project="D/P" entityId="501" writable onNavigate={onNavigate} onChanged={() => {}} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Login [1]' }))
    expect(onNavigate).toHaveBeenCalledWith(expect.objectContaining({ collection: 'test-instances', id: '12' }))
  })

  it('adding: a test already in the set cannot be added again; another is one POST with its id', async () => {
    const calls = serve()
    const onChanged = vi.fn()
    render(<TestSetPanel project="D/P" entityId="501" writable onNavigate={() => {}} onChanged={onChanged} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Add tests' }))
    await userEvent.type(screen.getByLabelText('Find tests by name'), 'Log{Enter}')
    await screen.findByText('Logout')
    expect(calls.find((c) => c.url.startsWith('/api/grid/tests'))!.url).toContain('filter=name%3A*Log*')
    expect(screen.getByText('In this set')).toBeTruthy()
    const addButtons = screen.getAllByRole('button', { name: 'Add' })
    expect(addButtons).toHaveLength(1)
    await userEvent.click(addButtons[0])
    await waitFor(() => expect(onChanged).toHaveBeenCalled())
    const post = calls.find((c) => c.method === 'POST')!
    expect(post.url).toContain('/api/records/test-sets/501/instances')
    expect(post.body).toEqual({ testId: '45' })
  })

  it('an empty set says so; read-only offers no Add', async () => {
    serve([])
    render(<TestSetPanel project="D/P" entityId="501" writable={false} onNavigate={() => {}} onChanged={() => {}} />)
    await screen.findByText('No tests in this set yet')
    expect(screen.queryByRole('button', { name: 'Add tests' })).toBeNull()
  })
})
