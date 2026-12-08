import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { Health } from '../api/client.ts'
import { HealthCard } from './HealthCard.tsx'
import { upstreamLines } from './health.ts'

const QUIET: Health['upstream'] = {
  windowMinutes: 60,
  read5xx: 0,
  readFailed: 0,
  sessionsDropped: 0,
  writeUnknown: 0,
  last: null,
  lastKind: null,
  lastStatus: 0,
}

function health(over: Partial<Health> = {}): Health {
  return {
    checkedAt: '2026-12-08T10:00:00Z',
    alm: { ok: true, millis: 230, problem: null },
    pool: { live: 3, idle: 2, max: 8 },
    upstream: QUIET,
    sidecar: { configured: true, reachable: true, otaRegistered: true, bits: 32 },
    runs: [
      {
        runId: 'ALTALM-GEN-a1',
        thisProject: true,
        project: 'PROJECT-1',
        startedAt: '2026-12-05T10:00:00Z',
        total: 11,
        state: 'FINISHED',
        done: 11,
      },
    ],
    runsProblem: null,
    ...over,
  }
}

function serve(...bodies: { status: number; body: unknown }[]) {
  const calls: string[] = []
  let i = 0
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      calls.push(url)
      const { status, body } = bodies[Math.min(i++, bodies.length - 1)]
      return { ok: status === 200, status, json: async () => body, text: async () => JSON.stringify(body) }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('HealthCard', () => {
  it('checks on open and shows every line, the badge carrying a word as well as a colour', async () => {
    const calls = serve({ status: 200, body: health() })
    render(<HealthCard project="D/P" />)
    expect(await screen.findByText(/Answering for this project, in 230 ms/)).toBeTruthy()
    expect(calls).toEqual(['/api/home/health?project=D%2FP'])
    expect(screen.getByText(/3 open, 2 idle, at most 8/)).toBeTruthy()
    expect(screen.getByText(/None in the last 60 minutes/)).toBeTruthy()
    expect(screen.getByText(/Running \(32-bit\)\./)).toBeTruthy()
    expect(screen.getByText('ALTALM-GEN-a1')).toBeTruthy()
    expect(screen.getByText(/finished, 11 of 11 rows/)).toBeTruthy()
    expect(screen.getAllByText('OK').length).toBe(4)
  })

  it('says what is wrong: ALM down, errors in the window, add-on down, no runs', async () => {
    serve({
      status: 200,
      body: health({
        alm: { ok: false, millis: 9000, problem: 'ALM answered HTTP 503 to every attempt.' },
        upstream: { ...QUIET, writeUnknown: 2, read5xx: 1, last: '2026-12-08T09:59:00Z', lastKind: 'WRITE_UNKNOWN', lastStatus: 500 },
        sidecar: { configured: true, reachable: false, otaRegistered: null, bits: null },
        runs: [],
      }),
    })
    render(<HealthCard project="D/P" />)
    expect(await screen.findByText(/Not answering for this project\. ALM answered HTTP 503/)).toBeTruthy()
    expect(screen.getByText(/2 writes with an unknown outcome/)).toBeTruthy()
    expect(screen.getByText(/Latest: a write with an unknown outcome \(HTTP 500\)/)).toBeTruthy()
    expect(screen.getByText(/Set up, but not answering/)).toBeTruthy()
    expect(screen.getByText(/No runs on this server yet/)).toBeTruthy()
    expect(screen.getAllByText('Down').length).toBe(3)
  })

  it('a full pool is "Busy", not a fault', async () => {
    serve({ status: 200, body: health({ pool: { live: 8, idle: 0, max: 8 } }) })
    render(<HealthCard project="D/P" />)
    expect(await screen.findByText('Busy')).toBeTruthy()
    expect(screen.getByText(/All 8 in use/)).toBeTruthy()
  })

  it('an add-on that is not set up is "Off", not a failure; Check again asks again; a refusal is shown', async () => {
    const calls = serve(
      { status: 200, body: health({ sidecar: { configured: false, reachable: null, otaRegistered: null, bits: null } }) },
      { status: 403, body: { error: 'access-denied', detail: 'This project is not enrolled.' } },
    )
    render(<HealthCard project="D/P" />)
    expect(await screen.findByText(/Not set up on this server/)).toBeTruthy()
    expect(screen.getByText('Off')).toBeTruthy()
    await userEvent.click(screen.getByRole('button', { name: 'Check again' }))
    expect((await screen.findByRole('alert')).textContent).toMatch(/not enrolled/)
    expect(calls).toHaveLength(2)
  })

  it('lists the worst trouble first', () => {
    expect(upstreamLines(QUIET)).toEqual([])
    expect(upstreamLines({ ...QUIET, read5xx: 3, sessionsDropped: 1, readFailed: 1, writeUnknown: 1 })).toEqual([
      '1 write with an unknown outcome (ALM answered 5xx; it may have saved)',
      '1 read that failed after every retry',
      '3 server errors on reads',
      '1 expired session replaced',
    ])
  })
})
