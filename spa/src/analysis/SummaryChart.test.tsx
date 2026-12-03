import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { AnalysisGraph, GroupBucket } from '../api/client.ts'
import { SummaryChart } from './SummaryChart.tsx'
import { shape } from './summaryShape.ts'

function b(value: string, size: number, children: GroupBucket[] = []): GroupBucket {
  return { value, label: value === '' ? '(none)' : value, size, expression: '', drill: value, children }
}

const SPLIT: AnalysisGraph = {
  collection: 'defects',
  x: { name: 'owner', label: 'Assigned To' },
  groupBy: { name: 'status', label: 'Status' },
  filters: [],
  buckets: [
    b('ann', 3, [b('Open', 2), b('Closed', 1)]),
    b('bob', 2, [b('Closed', 1), b('New', 1)]),
  ],
}

afterEach(cleanup)

describe('SummaryChart', () => {
  it('keeps ALM\u2019s order for bars and series; colour follows the series, not its rank', () => {
    const { series, rows } = shape(SPLIT)
    expect(rows.map((r) => [r.label, r.total])).toEqual([['ann', 3], ['bob', 2]])
    expect(series.map((s) => [s.label, s.color])).toEqual([
      ['Open', 'var(--series-1)'],
      ['Closed', 'var(--series-2)'],
      ['New', 'var(--series-3)'],
    ])
    expect(rows[1].parts.get('Closed')).toBe(1)
  })

  it('past eight series, the rest fold into a neutral "Other" - never a ninth hue', () => {
    const many = Array.from({ length: 10 }, (_, i) => b(`s${i}`, 1))
    const { series, rows } = shape({ ...SPLIT, buckets: [b('ann', 10, many)] })
    expect(series).toHaveLength(8)
    expect(series[7]).toMatchObject({ label: 'Other (3)', color: 'var(--text-muted)' })
    expect([...rows[0].parts.values()].reduce((x, y) => x + y, 0)).toBe(10)
  })

  it('names every series in a legend, labels every bar with its total, and offers every number as a table', async () => {
    render(<SummaryChart graph={SPLIT} />)
    expect(screen.getByRole('list', { name: 'Legend' }).textContent).toBe('OpenClosedNew')
    expect([...document.querySelectorAll('.summary-chart-total')].map((e) => e.textContent)).toEqual(['3', '2'])
    expect(document.querySelector('.summary-chart-segment')?.getAttribute('title')).toBe('ann \u00b7 Open: 2')

    await userEvent.click(screen.getByRole('button', { name: 'Show table' }))
    const cells = [...document.querySelectorAll('tbody tr')].map((tr) => [...tr.children].map((c) => c.textContent))
    expect(cells).toEqual([
      ['ann', '2', '1', '0', '3'],
      ['bob', '0', '1', '1', '2'],
    ])
  })

  it('says which filter the counts are under', () => {
    render(<SummaryChart graph={{ ...SPLIT, filters: [{ field: 'status', label: 'Status', condition: 'Blocked' }] }} />)
    expect(document.querySelector('.summary-chart-filter')?.textContent).toBe('Only where Status is Blocked')
  })

  it('an empty graph still says which filter emptied it', () => {
    render(<SummaryChart graph={{ ...SPLIT, buckets: [], filters: [{ field: 'status', label: 'Status', condition: 'Blocked' }] }} />)
    expect(screen.getByRole('status').textContent).toBe('No defects to count where Status is Blocked.')
  })

  it('says how it differs from ALM’s own rendering, when the server says it does', () => {
    render(<SummaryChart graph={{ ...SPLIT, note: 'These are the ungrouped age periods.' }} />)
    expect(document.querySelector('.summary-chart-note')?.textContent).toBe('These are the ungrouped age periods.')
  })

  it('one series needs no legend', () => {
    render(<SummaryChart graph={{ ...SPLIT, groupBy: null, buckets: [b('ann', 3), b('bob', 2)] }} />)
    expect(screen.queryByRole('list', { name: 'Legend' })).toBeNull()
  })
})
