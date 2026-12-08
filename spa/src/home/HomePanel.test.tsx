import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { HomePanel } from './HomePanel.tsx'
import { censusColumns, delta, parseFile, toFile } from './census.ts'

/** My Homepage's census (P7b) - invented projects and counts. */

const PROJECTS = [
  { domain: 'D', project: 'ALPHA', writable: true },
  { domain: 'D', project: 'BETA', writable: true },
]

function census(project: string, counts: Record<string, number>, errors: Record<string, string> = {}) {
  return { project, readAt: '2026-12-04T05:00:00Z', counts, errors }
}

function serve(byProject: Record<string, { status: number; body: unknown }>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      const u = new URL(url, 'http://x')
      if (u.pathname === '/api/home/recent') return { ok: true, status: 200, json: async () => [] }
      // The health card's own tests cover it; here it just must not get a census body.
      if (u.pathname === '/api/home/health') return { ok: false, status: 503, json: async () => ({}) }
      const r = byProject[u.searchParams.get('project') ?? ''] ?? { status: 500, body: {} }
      return { ok: r.status === 200, status: r.status, json: async () => r.body }
    }),
  )
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('census helpers', () => {
  it('a delta needs a number on both sides; zero is a real answer', () => {
    const now = census('D/A', { tests: 5, runs: 2 })
    const then = census('D/A', { tests: 3, runs: 2 })
    expect(delta(now, then, 'tests')).toBe(2)
    expect(delta(now, then, 'runs')).toBe(0)
    expect(delta(now, then, 'defects')).toBeNull()
    expect(delta(now, undefined, 'tests')).toBeNull()
  })

  it('round-trips its own export and refuses anything else with a reason', () => {
    const file = toFile([census('D/A', { tests: 1 })], new Date('2026-12-04T00:00:00Z'))
    expect(parseFile(JSON.stringify(file)).censuses[0].counts.tests).toBe(1)
    expect(() => parseFile('not json')).toThrow(/not JSON/)
    expect(() => parseFile('{"kind":"other"}')).toThrow(/not an Alt-ALM census/)
    expect(() => parseFile('{"kind":"alt-alm-census","version":2,"censuses":[]}')).toThrow(/version 2/)
    expect(() => parseFile('{"kind":"alt-alm-census","version":1,"censuses":[{"counts":{}}]}')).toThrow(/project/)
  })

  it('keeps a collection the server counted even when this build has no label for it', () => {
    expect(censusColumns([census('D/A', { 'new-thing': 1 })])).toContain('new-thing')
  })
})

describe('HomePanel', () => {
  it('counts every enrolled project, and says which collection could not be read instead of showing zero', async () => {
    serve({
      'D/ALPHA': { status: 200, body: census('D/ALPHA', { requirements: 233, defects: 80 }) },
      'D/BETA': { status: 200, body: census('D/BETA', { requirements: 1 }, { defects: 'ALM answered 500' }) },
    })
    render(<HomePanel projects={PROJECTS} current="D/ALPHA" />)

    const alpha = (await screen.findByRole('rowheader', { name: 'ALPHA' })).closest('tr')!
    expect(await within(alpha).findByText('233')).toBeTruthy()
    const beta = screen.getByRole('rowheader', { name: 'BETA' }).closest('tr')!
    expect(await within(beta).findByText('not read')).toBeTruthy()
    expect(within(beta).queryByText('0')).toBeNull()
  })

  it('a project the server refuses gets its reason across the row', async () => {
    serve({
      'D/ALPHA': { status: 200, body: census('D/ALPHA', { requirements: 2 }) },
      'D/BETA': { status: 403, body: { error: 'access-denied', detail: 'This project is not enrolled.' } },
    })
    render(<HomePanel projects={PROJECTS} current={null} />)
    expect(await screen.findByText('This project is not enrolled.')).toBeTruthy()
  })

  it('compares against an exported file and shows the signed change per cell', async () => {
    serve({
      'D/ALPHA': { status: 200, body: census('D/ALPHA', { requirements: 240, defects: 80 }) },
      'D/BETA': { status: 200, body: census('D/BETA', { requirements: 1 }) },
    })
    const { container } = render(<HomePanel projects={PROJECTS} current={null} />)
    await screen.findByText('240')

    const baseline = toFile([census('D/ALPHA', { requirements: 233, defects: 82 })])
    const input = container.querySelector('input[type="file"]') as HTMLInputElement
    await userEvent.upload(input, new File([JSON.stringify(baseline)], 'census.json', { type: 'application/json' }))

    expect(await screen.findByText('+7')).toBeTruthy()
    expect(screen.getByText('−2')).toBeTruthy()
    expect(screen.getByText(/not in the file/)).toBeTruthy()
  })
})
