import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { KeyChange } from './KeyChange.tsx'

/** P7c: anyone may change the key, nobody can read it; ALM tests it first. Invented values. */

type Call = { url: string; method: string; body?: unknown }

function serve(rotate: { status: number; body: unknown }, status = { source: 'file', changedAt: '2026-12-01T10:00:00Z' }) {
  const calls: Call[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET'
      calls.push({ url, method, body: init?.body ? JSON.parse(String(init.body)) : undefined })
      const r = method === 'POST' ? rotate : { status: 200, body: status }
      return { ok: r.status < 300, status: r.status, json: async () => r.body }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

async function openAndType(id: string, secret: string) {
  await userEvent.click(screen.getByText('Change the ALM API key…'))
  await userEvent.type(screen.getByLabelText('Client ID'), id)
  await userEvent.type(screen.getByLabelText('Secret'), secret)
}

describe('KeyChange', () => {
  it('the secret is a password field; a key ALM accepts is saved, the form forgets it, the card re-checks', async () => {
    const calls = serve({ status: 200, body: { status: 'rotated', changedAt: '2026-12-09T12:00:00Z' } })
    const onRotated = vi.fn()
    render(<KeyChange onRotated={onRotated} />)
    await openAndType(' new-id ', 's3cret')
    expect((screen.getByLabelText('Secret') as HTMLInputElement).type).toBe('password')
    await userEvent.click(screen.getByRole('button', { name: 'Test and save' }))

    await waitFor(() => expect(onRotated).toHaveBeenCalledTimes(1))
    const post = calls.find((c) => c.method === 'POST')!
    expect(post.url).toBe('/api/admin/credentials')
    expect(post.body).toEqual({ clientId: 'new-id', secret: 's3cret' })
    expect((screen.getByLabelText('Secret') as HTMLInputElement).value).toBe('')
    expect((screen.getByLabelText('Client ID') as HTMLInputElement).value).toBe('')
    expect(screen.getByRole('status').textContent).toContain('now uses it')
  })

  it('a key ALM refuses says so in the server’s words, and nothing re-checks', async () => {
    serve({ status: 422, body: { error: 'key-refused', detail: 'ALM did not accept this client ID and secret. Nothing was changed.' } })
    const onRotated = vi.fn()
    render(<KeyChange onRotated={onRotated} />)
    await openAndType('bad', 'bad')
    await userEvent.click(screen.getByRole('button', { name: 'Test and save' }))
    expect((await screen.findByRole('status')).textContent).toContain('did not accept')
    expect(onRotated).not.toHaveBeenCalled()
  })

  it('a key held in properties offers no form', async () => {
    serve({ status: 200, body: {} }, { source: 'properties', changedAt: null } as never)
    render(<KeyChange onRotated={() => {}} />)
    await userEvent.click(screen.getByText('Change the ALM API key…'))
    expect(await screen.findByText(/can only be changed there/)).toBeTruthy()
    expect(screen.queryByLabelText('Secret')).toBeNull()
  })
})
