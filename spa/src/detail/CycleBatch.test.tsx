import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { CycleBatch } from './CycleBatch.tsx'
import { addDays, daysBetween, nextCycleStart, planCycles } from './releaseDates.ts'

/** ALM's "Multiple New Cycles": back-to-back cycles, checked against the window, created one POST at a time. */

type Call = { url: string; body: { fields: Record<string, string> } }

function serve(outcomes: { status: number; body: unknown }[]) {
  const calls: Call[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, body: JSON.parse(String(init?.body)) })
      const o = outcomes[Math.min(calls.length - 1, outcomes.length - 1)]
      return { ok: o.status < 300, status: o.status, json: async () => o.body }
    }),
  )
  return calls
}

const COMMITTED = { status: 201, body: { outcome: 'COMMITTED', id: '9', retried: false } }
const UNKNOWN = { status: 502, body: { outcome: 'UNKNOWN', id: null, verified: false, detail: 'ALM 500' } }

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const PROPS = { project: 'D/P', releaseId: '1001', releaseStart: '2026-01-01', releaseEnd: '2026-03-31', cycleEnds: ['2026-01-14'] }

describe('CycleBatch', () => {
  it('previews cycles from the day after the last one, then creates them in order', async () => {
    const calls = serve([COMMITTED])
    const onAdded = vi.fn()
    render(<CycleBatch {...PROPS} onAdded={onAdded} />)
    await userEvent.click(screen.getByText('New cycles…'))
    const days = screen.getByLabelText('Days each')
    await userEvent.clear(days)
    await userEvent.type(days, '14')
    const rows = within(screen.getByRole('table', { name: 'Cycles to create' })).getAllByRole('row').slice(1)
    expect(rows.map((r) => r.textContent)).toEqual([
      'Cycle 12026-01-152026-01-28Yes',
      'Cycle 22026-01-292026-02-11Yes',
      'Cycle 32026-02-122026-02-25Yes',
    ])
    await userEvent.click(screen.getByRole('button', { name: 'Create 3 cycles' }))
    await waitFor(() => expect(onAdded).toHaveBeenCalledTimes(1))
    expect(calls.map((c) => c.body.fields.name)).toEqual(['Cycle 1', 'Cycle 2', 'Cycle 3'])
    expect(calls[0].url).toContain('/api/records/release-cycles')
    expect(calls[1].body.fields).toMatchObject({ 'parent-id': '1001', 'start-date': '2026-01-29', 'end-date': '2026-02-11' })
    expect(screen.getByText(/Created 3 of 3/)).toBeTruthy()
  })

  it('a plan that runs past the release names the cycle and sends nothing', async () => {
    const calls = serve([COMMITTED])
    render(<CycleBatch {...PROPS} onAdded={() => {}} />)
    await userEvent.click(screen.getByText('New cycles…'))
    const days = screen.getByLabelText('Days each')
    await userEvent.clear(days)
    await userEvent.type(days, '40')
    expect(screen.getByRole('status').textContent).toContain('Cycle 2: It ends after the release does')
    expect((screen.getByRole('button', { name: 'Create 3 cycles' }) as HTMLButtonElement).disabled).toBe(true)
    expect(calls).toHaveLength(0)
  })

  it('stops at an unknown outcome: the rest are not sent, and nothing offers a retry', async () => {
    const calls = serve([COMMITTED, UNKNOWN])
    const onAdded = vi.fn()
    render(<CycleBatch {...PROPS} onAdded={onAdded} />)
    await userEvent.click(screen.getByText('New cycles…'))
    await userEvent.click(screen.getByRole('button', { name: 'Create 3 cycles' }))
    await waitFor(() => expect(onAdded).toHaveBeenCalled())
    expect(calls).toHaveLength(2)
    const rows = within(screen.getByRole('table', { name: 'Cycles to create' })).getAllByRole('row').slice(1)
    expect(rows[0].textContent).toContain('Created')
    expect(rows[1].textContent).toContain('may exist')
    expect(rows[2].textContent).toContain('Not sent')
    expect((screen.getByRole('button', { name: 'Create 3 cycles' }) as HTMLButtonElement).disabled).toBe(true)
  })
})

describe('cycle planning', () => {
  it('lays cycles end to end and checks each against the window', () => {
    const plan = planCycles(' Sprint ', 2, '2026-02-27', 3, '2026-01-01', '2026-03-03')
    expect(plan).toEqual([
      { name: 'Sprint 1', start: '2026-02-27', end: '2026-03-01', problem: null },
      { name: 'Sprint 2', start: '2026-03-02', end: '2026-03-04', problem: 'It ends after the release does (2026-03-03).' },
    ])
    expect(planCycles('x', 0, '2026-01-01', 3, '', '')).toEqual([])
    expect(planCycles('x', 2, 'nope', 3, '', '')).toEqual([])
  })

  it('date arithmetic is calendar-exact across months and years', () => {
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01')
    expect(addDays('2028-02-28', 1)).toBe('2028-02-29')
    expect(daysBetween('2026-01-01', '2026-01-31')).toBe(31)
    expect(daysBetween('2026-02-01', '2026-01-01')).toBe(0)
    expect(nextCycleStart(['2026-01-14', '', '2026-02-01'], '2026-01-01')).toBe('2026-02-02')
    expect(nextCycleStart([], '2026-01-01')).toBe('2026-01-01')
  })
})
