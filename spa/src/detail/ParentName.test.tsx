import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import { ParentName } from './ParentName.tsx'

/** A test's Number `parent-id` shown as its folder's name (polish pass, 2026-12-09). Invented names. */

function serve(status: number, name?: string) {
  const calls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      calls.push(url)
      const body = { collection: 'test-folders', writable: true, columns: [], rows: name ? [{ id: '7', values: { name: [name] } }] : [], page: {} }
      return { ok: status < 300, status, json: async () => body }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('ParentName', () => {
  it('shows the folder name, with the id kept in the title', async () => {
    const calls = serve(200, 'Regression')
    render(<ParentName project="D/P" tree="test-folders" id="7" />)
    const el = await screen.findByText('Regression')
    expect(el.getAttribute('title')).toBe('id 7')
    expect(calls[0]).toMatch(/^\/api\/detail\/test-folders\/7\?/)
  })

  it('falls back to the id when the folder cannot be read', async () => {
    serve(404)
    render(<ParentName project="D/P" tree="test-folders" id="7" />)
    expect(await screen.findByText('7')).toBeTruthy()
  })

  it('names the Unattached sentinel without asking the server, which has no row for it', () => {
    const calls = serve(200, 'never')
    render(<ParentName project="D/P" tree="test-folders" id="-2" />)
    expect(screen.getByText('Unattached')).toBeTruthy()
    expect(calls).toHaveLength(0)
  })
})
