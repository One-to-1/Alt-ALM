import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { AnalysisGraph } from '../api/client.ts'
import { TimeChart } from './TimeChart.tsx'

/** ALM's Progress / Trend graphs over OTA (probe 66): a bucket per day, a child per group-by value. */

function day(date: string, failed: number, passed: number) {
  return {
    value: date,
    label: date,
    size: failed + passed,
    expression: '',
    drill: date,
    children: [
      { value: 'Failed', label: 'Failed', size: failed, expression: '', drill: 'Failed', children: [] },
      { value: 'Passed', label: 'Passed', size: passed, expression: '', drill: 'Passed', children: [] },
    ],
  }
}

const PROGRESS: AnalysisGraph = {
  collection: 'test-instances',
  x: { name: 'date', label: 'Date' },
  groupBy: { name: 'status', label: 'Status' },
  filters: [],
  buckets: [day('2026-12-01', 1, 2), day('2026-12-02', 1, 3), day('2026-12-03', 0, 4)],
  kind: 'progress',
}

afterEach(cleanup)

describe('TimeChart', () => {
  it('draws one line per series with a legend, and names the last day’s values for screen readers', () => {
    render(<TimeChart graph={PROGRESS} />)
    expect(document.querySelectorAll('.time-chart-line')).toHaveLength(2)
    expect(screen.getByRole('list', { name: 'Legend' }).textContent).toBe('FailedPassed')
    expect(screen.getByRole('img').getAttribute('aria-label')).toBe(
      'test-instances by day, 2026-12-01 to 2026-12-03: Failed 0, Passed 4 on the last day',
    )
    expect(document.querySelector('.summary-chart-caption')?.textContent).toContain('test-instances by day, split by Status')
  })

  it('the table view holds every number', async () => {
    render(<TimeChart graph={PROGRESS} />)
    await userEvent.click(screen.getByRole('button', { name: 'Show table' }))
    const cells = Array.from(document.querySelectorAll('tbody tr')).map((tr) => tr.textContent)
    expect(cells).toEqual(['2026-12-01123', '2026-12-02134', '2026-12-03044'])
  })

  it('the crosshair reads every series for the day under the pointer', () => {
    render(<TimeChart graph={PROGRESS} />)
    const hit = document.querySelector('.time-chart-hit') as SVGRectElement
    hit.getBoundingClientRect = () => ({ left: 0, width: 100, top: 0, height: 10, right: 100, bottom: 10, x: 0, y: 0, toJSON: () => ({}) })
    fireEvent.pointerMove(hit, { clientX: 99 })
    expect(screen.getByRole('status').textContent).toBe('2026-12-03Failed: 0Passed: 4')
    fireEvent.pointerLeave(hit)
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('a trend graph says it counts changes; an empty one says ALM recorded none', () => {
    render(<TimeChart graph={{ ...PROGRESS, kind: 'trend' }} />)
    expect(document.querySelector('.summary-chart-caption')?.textContent).toContain('changes to Status, by day')
    cleanup()
    render(<TimeChart graph={{ ...PROGRESS, kind: 'trend', buckets: [] }} />)
    expect(screen.getByRole('status').textContent).toBe('ALM recorded no changes in this period.')
  })
})
