import { afterEach, describe, expect, it, vi } from 'vitest'
import { ApiError, fetchGenerationRun, previewGeneration, startGeneration } from './client.ts'
import type { GenerationPlan } from './client.ts'

/** The generator's client: its error mapping, and which failures may be retried. */

const PLAN: GenerationPlan = {
  domain: 'DOM',
  project: 'SANDBOX',
  seed: null,
  counts: {},
  density: {},
  options: {},
}

function respond(status: number, body: unknown) {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue({ ok: status >= 200 && status < 300, status, json: async () => body }),
  )
}

afterEach(() => vi.unstubAllGlobals())

describe('generator client', () => {
  it('a 403 access-denied becomes ApiError kind access-denied, carrying the refusal code', async () => {
    respond(403, { error: 'access-denied', code: 'NOT_ALLOWLISTED', detail: 'NOT_ALLOWLISTED: no' })
    const err = await previewGeneration(PLAN).catch((e: unknown) => e)
    expect(err).toBeInstanceOf(ApiError)
    expect((err as ApiError).kind).toBe('access-denied')
    expect((err as ApiError).code).toBe('NOT_ALLOWLISTED')
    expect((err as ApiError).retryable).toBe(false)
  })

  it('a 2xx preview with no `outcome` member is an answer, not an uninterpretable write', async () => {
    respond(200, { target: {}, plan: PLAN, preview: { runId: 'abc123' } })
    await expect(previewGeneration(PLAN)).resolves.toMatchObject({ preview: { runId: 'abc123' } })
  })

  it('a network failure on start is NOT retryable — the run may have started', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('connection reset')))
    const err = (await startGeneration(PLAN, 'abc123', 'd').catch((e: unknown) => e)) as ApiError
    expect(err.kind).toBe('network')
    expect(err.retryable).toBe(false)
  })

  it('a network failure on preview IS retryable — a preview writes nothing', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('connection reset')))
    const err = (await previewGeneration(PLAN).catch((e: unknown) => e)) as ApiError
    expect(err.retryable).toBe(true)
  })

  it('run-in-progress and not-found are their own kinds', async () => {
    respond(409, { error: 'run-in-progress', code: 'RUN_IN_PROGRESS', detail: 'RUN_IN_PROGRESS: busy' })
    const busy = (await startGeneration(PLAN, 'abc123', 'd').catch((e: unknown) => e)) as ApiError
    expect(busy.kind).toBe('run-in-progress')
    expect(busy.code).toBe('RUN_IN_PROGRESS')

    respond(404, { error: 'not-found', detail: 'no run abc123' })
    const missing = (await fetchGenerationRun('abc123').catch((e: unknown) => e)) as ApiError
    expect(missing.kind).toBe('not-found')
  })
})
