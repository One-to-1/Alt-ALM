import { cleanup, render, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import type { RiskRow } from '../api/client.ts'
import { RiskHeatGrid } from './RiskHeatGrid.tsx'

const GRID = {
  risk: ['A', 'B', 'C'],
  complexity: ['1', '2', '3'],
  testingLevel: [
    ['1-Full', '2-Partial', '4-None'],
    ['2-Partial', '3-Basic', '4-None'],
    ['3-Basic', '4-None', null],
  ],
  levels: ['1-Full', '2-Partial', '3-Basic', '4-None'],
}

const row = (id: string, risk: string, fc: string, hours: number): RiskRow => ({
  id, name: 'r' + id, status: 'ANALYZED', risk, functionalComplexity: fc, testingLevel: '2-Partial',
  testingHours: hours, exactHours: hours, custom: false, note: null,
})

afterEach(cleanup)

describe('RiskHeatGrid', () => {
  it('labels every cell with its level, risk down and complexity across', () => {
    render(<RiskHeatGrid grid={GRID} rows={[]} />)
    const rows = screen.getAllByRole('row')
    expect(within(rows[1]).getByRole('rowheader').textContent).toBe('A')
    expect(within(rows[1]).getAllByRole('cell').map((c) => c.querySelector('.risk-heat-level')?.textContent))
      .toEqual(['1-Full', '2-Partial', '4-None'])
  })

  it('shades by the level’s place in the list — first level darkest — and never guesses a missing one', () => {
    const { container } = render(<RiskHeatGrid grid={GRID} rows={[]} />)
    const cells = [...container.querySelectorAll('td')]
    expect(cells[0].className).toContain('heat-3') // 1-Full
    expect(cells[2].className).toContain('heat-0') // 4-None
    expect(cells[8].className).not.toMatch(/heat-\d/)
    expect(cells[8].textContent).toContain('?')
  })

  it('counts the analyzed requirements in each cell with their hours, and ignores the rest', () => {
    const skipped: RiskRow = { ...row('9', 'A', '1', 0), status: 'NOT_ASSESSED', risk: null, functionalComplexity: null }
    const { container } = render(
      <RiskHeatGrid grid={GRID} rows={[row('1', 'B', '2', 10), row('2', 'B', '2', 4), skipped]} />,
    )
    const cells = [...container.querySelectorAll('td')]
    expect(cells[4].textContent).toContain('2 · 14 h')
    expect(cells[4].getAttribute('title')).toContain('2 requirements, 14 h')
    expect(cells[0].textContent).toContain('—')
  })

  it('marks requirements that use their own custom level, so their hours are not read as the policy’s', () => {
    const custom: RiskRow = { ...row('3', 'A', '1', 4), custom: true, testingLevel: '3-Basic' }
    const { container } = render(<RiskHeatGrid grid={GRID} rows={[custom]} />)
    const cell = container.querySelectorAll('td')[0]
    expect(cell.textContent).toContain('1 custom')
    expect(cell.getAttribute('title')).toContain('uses its own custom level')
  })
})
