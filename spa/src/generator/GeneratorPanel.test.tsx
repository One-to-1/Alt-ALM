import { afterEach, describe, expect, it, vi } from 'vitest'
import { act, cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { GeneratorPanel } from './GeneratorPanel.tsx'
import type { Project } from '../api/client.ts'

/**
 * The generator panel's gating and run handling (P4a S8).
 *
 * The rules worth pinning: Run appears only for an executable project with a problem-free preview of
 * the form as it stands; it never consults `Project.writable`; the run is started with the
 * preview's run id and digest; and a stopped run offers Resume and Clean up, never Retry.
 */

const PROJECT: Project = { domain: 'DOM', project: 'SANDBOX', writable: true }

function config(executable: boolean, plannable = true) {
  return {
    target: { domain: 'DOM', project: 'SANDBOX', pseudonym: 'PROJECT-1', sandbox: true },
    plannable,
    executable,
    refusal: executable ? null : { code: 'EXECUTE_DISABLED', detail: 'execution is switched off' },
    prefix: 'ALTALM-GEN',
    maxRowsPerRun: 500,
  }
}

function previewBody(problems: unknown[] = []) {
  return {
    target: config(true).target,
    plan: {
      domain: 'DOM',
      project: 'SANDBOX',
      seed: '42',
      counts: { testFolders: 1 },
      density: {},
      options: { testSubtypeId: 'MANUAL', dateAnchor: '2026-12-01' },
    },
    preview: {
      runId: 'abc123',
      seed: '42',
      digest: 'd'.repeat(64),
      dateAnchor: '2026-12-01',
      counts: { requirements: 2, tests: 1 },
      levels: [['requirements']],
      samples: {
        requirements: [
          { field: 'name', values: ['ALTALM-GEN-abc123-REQ-001'] },
          { field: 'parent-id', values: ['<root:0>'] },
          { field: 'type-id', values: ['3'] },
        ],
      },
      problems,
      estimatedRequests: 3,
      unverified: [],
    },
  }
}

interface Route {
  match: (url: string, init?: RequestInit) => boolean
  status?: number
  body: unknown | (() => unknown)
}

/** A fetch stub answering by URL; every call is recorded. */
function serve(routes: Route[]) {
  const calls: { url: string; init?: RequestInit }[] = []
  const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    calls.push({ url, init })
    const route = routes.find((r) => r.match(url, init))
    if (!route) throw new Error(`unrouted ${url}`)
    const status = route.status ?? 200
    const body = typeof route.body === 'function' ? (route.body as () => unknown)() : route.body
    return { ok: status >= 200 && status < 300, status, json: async () => body }
  })
  vi.stubGlobal('fetch', fetchMock)
  return calls
}

const configRoute = (executable: boolean, plannable = true): Route => ({
  match: (u) => u.startsWith('/api/generator/config'),
  body: config(executable, plannable),
})
const previewRoute = (problems: unknown[] = []): Route => ({
  match: (u) => u === '/api/generator/preview',
  body: previewBody(problems),
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe('GeneratorPanel', () => {
  it('shows no Run button and the refusal when the project is not executable — even though it is writable', async () => {
    serve([configRoute(false), previewRoute()])
    render(<GeneratorPanel project={PROJECT} />)
    await screen.findByText(/Preview only/)
    expect(screen.getByText(/EXECUTE_DISABLED/)).not.toBeNull()

    await userEvent.click(screen.getByRole('button', { name: 'Preview' }))
    await screen.findByText(/rows ·/)
    expect(screen.queryByRole('button', { name: /^Run / })).toBeNull()
  })

  it('a project the generator may not plan shows the refusal and no form', async () => {
    serve([
      {
        match: (u) => u.startsWith('/api/generator/config'),
        body: { ...config(false, false), refusal: { code: 'NOT_ALLOWLISTED', detail: 'not on the list' } },
      },
    ])
    render(<GeneratorPanel project={PROJECT} />)
    await screen.findByText(/cannot be used on this project/)
    expect(screen.getByText(/NOT_ALLOWLISTED/)).not.toBeNull()
    expect(screen.queryByRole('button', { name: 'Preview' })).toBeNull()
  })

  it('renders the preview sample fields in wire order', async () => {
    serve([configRoute(true), previewRoute()])
    const { container } = render(<GeneratorPanel project={PROJECT} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Preview' }))
    await screen.findByText(/rows ·/)
    const terms = [...container.querySelectorAll('section[aria-label="Sample requirements"] dt')].map(
      (d) => d.textContent,
    )
    expect(terms).toEqual(['name', 'parent-id', 'type-id'])
  })

  it('a preview with problems offers no Run', async () => {
    serve([configRoute(true), previewRoute([{ nodeKey: 'plan', field: 'x', code: 'bad', detail: 'nope' }])])
    render(<GeneratorPanel project={PROJECT} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Preview' }))
    await screen.findByText(/cannot be run as it is/)
    expect(screen.queryByRole('button', { name: /^Run / })).toBeNull()
  })

  it('editing the form after a preview removes Run', async () => {
    serve([configRoute(true), previewRoute()])
    render(<GeneratorPanel project={PROJECT} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Preview' }))
    expect(await screen.findByRole('button', { name: /^Run / })).not.toBeNull()

    await userEvent.type(screen.getByLabelText('Defects'), '1')
    expect(screen.queryByRole('button', { name: /^Run / })).toBeNull()
  })

  it('starts the run with the stamped plan, the run id and the previewed digest', async () => {
    const calls = serve([
      configRoute(true),
      previewRoute(),
      { match: (u) => u === '/api/generator/runs', status: 202, body: { runId: 'abc123' } },
      {
        match: (u) => u === '/api/generator/runs/abc123',
        body: { runId: 'abc123', state: 'FINISHED', done: 3, total: 3, currentKey: null, halt: null, ids: {},
          throughput: { rows: 3, requests: 3, p50Ms: 1, p95Ms: 1, rowsPerMinute: 100, verifiedUnknown: 0, retried: 0 } },
      },
    ])
    render(<GeneratorPanel project={PROJECT} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Preview' }))
    await userEvent.click(await screen.findByRole('button', { name: /^Run / }))
    await screen.findByText('Finished')

    const start = calls.find((c) => c.url === '/api/generator/runs')
    const body = JSON.parse(String(start?.init?.body))
    expect(body.runId).toBe('abc123')
    expect(body.previewedDigest).toBe('d'.repeat(64))
    expect(body.plan.seed).toBe('42')
    expect(body.plan.options.dateAnchor).toBe('2026-12-01')
  })

  it('a HALTED run offers Resume and Clean up, and never Retry', async () => {
    serve([
      configRoute(true),
      {
        match: (u) => u === '/api/generator/runs/beef01',
        body: { runId: 'beef01', state: 'HALTED', done: 2, total: 5, currentKey: 'REQ-003',
          halt: { key: 'REQ-003', kind: 'UNRESOLVED_UNKNOWN', errorId: 'qccore.general-error', detail: 'General Error' },
          ids: {}, throughput: { rows: 2, requests: 3, p50Ms: 1, p95Ms: 1, rowsPerMinute: 50, verifiedUnknown: 0, retried: 0 } },
      },
    ])
    const { container } = render(<GeneratorPanel project={PROJECT} />)
    await userEvent.type(await screen.findByPlaceholderText(/run id/), 'beef01')
    await userEvent.click(screen.getByRole('button', { name: 'Open' }))
    await screen.findByText(/Stopped — some rows may be written/)

    expect(screen.getByRole('button', { name: 'Resume' })).not.toBeNull()
    expect(screen.getByRole('button', { name: /Clean up this run/ })).not.toBeNull()
    expect(container.textContent ?? '').not.toMatch(/retry/i)
    expect(container.querySelector('.gen-run')?.getAttribute('class')).toContain('tone-unknown')
  })

  it('polls once a second while RUNNING and stops at FINISHED', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let n = 0
    const calls = serve([
      configRoute(true),
      {
        match: (u) => u === '/api/generator/runs/cafe01',
        body: () => {
          n++
          return { runId: 'cafe01', state: n < 3 ? 'RUNNING' : 'FINISHED', done: n, total: 3, currentKey: null,
            halt: null, ids: {}, throughput: { rows: n, requests: n, p50Ms: 1, p95Ms: 1, rowsPerMinute: 60, verifiedUnknown: 0, retried: 0 } }
        },
      },
    ])
    render(<GeneratorPanel project={PROJECT} />)
    const user = userEvent.setup({ advanceTimers: vi.advanceTimersByTime })
    await user.type(await screen.findByPlaceholderText(/run id/), 'cafe01')
    await user.click(screen.getByRole('button', { name: 'Open' }))
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000)
    })
    await waitFor(() => expect(screen.getByText('Finished')).not.toBeNull())
    const polls = calls.filter((c) => c.url === '/api/generator/runs/cafe01').length
    await act(async () => {
      await vi.advanceTimersByTimeAsync(5000)
    })
    expect(calls.filter((c) => c.url === '/api/generator/runs/cafe01').length).toBe(polls)
    expect(polls).toBe(3)
  })
})
