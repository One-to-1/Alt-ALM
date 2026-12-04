import { afterEach, describe as group, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { QualityReport } from '../api/client.ts'
import { QualityCard } from './QualityCard.tsx'
import { describe } from './quality.ts'

/** Data quality (P7b #5) - invented project, records and fields. */

function report(over: Partial<QualityReport> = {}): QualityReport {
  return {
    project: 'D/A',
    readAt: '2026-12-04T10:00:00Z',
    findings: [],
    checkedRows: { tests: 10, defects: 5 },
    errors: {},
    ...over,
  }
}

function stub(body: QualityReport) {
  const fetchMock = vi.fn(async (_url: string) => ({ ok: true, status: 200, json: async () => body }))
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

group('QualityCard', () => {
  it('does not read anything until asked: a check reads every record', () => {
    const fetchMock = stub(report())
    render(<QualityCard project="D/A" />)
    expect(fetchMock).not.toHaveBeenCalled()
    expect(screen.getByText(/Not run yet/)).toBeTruthy()
  })

  it('a clean project says how much was checked', async () => {
    const fetchMock = stub(report())
    render(<QualityCard project="D/A" />)
    await userEvent.click(screen.getByRole('button', { name: 'Run the checks' }))
    expect(await screen.findByText(/No problems found in 15 records across 2 collections/)).toBeTruthy()
    expect(String(fetchMock.mock.calls[0][0])).toContain('/api/home/quality?project=D%2FA')
  })

  it('lists each finding with its count and examples', async () => {
    stub(
      report({
        findings: [
          {
            kind: 'orphan', collection: 'test-instances', field: 'test-id', target: 'test', count: 25,
            samples: [{ id: '11', name: 'Login', detail: 'test-id = 99' }],
          },
          {
            kind: 'empty-required', collection: 'defects', field: 'severity', target: 'Severity', count: 1,
            samples: [{ id: '3', name: 'Crash', detail: 'Severity' }],
          },
        ],
      }),
    )
    render(<QualityCard project="D/A" />)
    await userEvent.click(screen.getByRole('button', { name: 'Run the checks' }))
    expect(await screen.findByText(/2 problems affecting 26 records, in 15 records checked/)).toBeTruthy()
    expect(screen.getByText('Broken reference')).toBeTruthy()
    expect(screen.getByText('Required but empty')).toBeTruthy()
    expect(screen.getByText('First 1 of 25.')).toBeTruthy()
  })

  it('⚠️ an unchecked collection is said out loud, not silently absent', async () => {
    stub(report({ errors: { runs: 'runs reports 25000 matching rows, more than the 20000 this read allows' } }))
    render(<QualityCard project="D/A" />)
    await userEvent.click(screen.getByRole('button', { name: 'Run the checks' }))
    expect(await screen.findByText(/Not checked - references into these are not judged/)).toBeTruthy()
    expect(screen.getByText(/25000 matching rows/)).toBeTruthy()
  })
})

group('describe', () => {
  it('words each kind in the user’s terms', () => {
    const base = { collection: 'tests', field: 'parent-id', count: 2, samples: [] }
    expect(describe({ ...base, kind: 'orphan', target: 'test-folder' })).toBe(
      '2 tests records: parent-id points at a test-folder that does not exist',
    )
    expect(describe({ ...base, kind: 'duplicate', field: 'name', target: 'same parent' })).toBe(
      '2 tests records share a name with another under the same parent',
    )
    expect(describe({ ...base, kind: 'empty-required', field: 'user-01', target: 'Customer', count: 1 })).toBe(
      '1 tests record leaves Customer empty',
    )
  })
})
