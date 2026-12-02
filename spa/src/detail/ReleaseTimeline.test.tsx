import { cleanup, render } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import { ReleaseTimeline } from './ReleaseTimeline.tsx'

afterEach(cleanup)

const CYCLES = [
  { id: '1', name: 'Whole', start: '2027-01-01', end: '2027-03-31' },
  { id: '2', name: 'Feb', start: '2027-02-01', end: '2027-02-28' },
]

describe('ReleaseTimeline', () => {
  it('a cycle equal to the release window fills the track; month ticks inside the window', () => {
    const { container } = render(<ReleaseTimeline start="2027-01-01" end="2027-03-31" cycles={CYCLES} today="2026-12-02" />)
    const bars = [...container.querySelectorAll<HTMLElement>('.timeline-bar')]
    expect(parseFloat(bars[0].style.left)).toBe(0)
    expect(parseFloat(bars[0].style.width)).toBe(100)
    expect(parseFloat(bars[1].style.left)).toBeCloseTo((31 / 90) * 100, 2)
    expect([...container.querySelectorAll('.timeline-tick')]).toHaveLength(2)
  })

  it('says milestones are not drawn, and marks today only when inside the window', () => {
    const outside = render(<ReleaseTimeline start="2027-01-01" end="2027-03-31" cycles={CYCLES} today="2026-12-02" />)
    expect(outside.container.textContent).toContain('Milestones cannot be read')
    expect(outside.container.querySelector('.timeline-today')).toBeNull()
    cleanup()
    const inside = render(<ReleaseTimeline start="2027-01-01" end="2027-03-31" cycles={CYCLES} today="2027-02-15" />)
    expect(inside.container.querySelector('.timeline-today')).not.toBeNull()
  })

  it('a bar too narrow for its name carries it outside, on a chip', () => {
    const { container } = render(
      <ReleaseTimeline start="2027-01-01" end="2027-03-31" cycles={[{ id: '3', name: 'One day', start: '2027-02-20', end: '2027-02-20' }]} />,
    )
    expect(container.querySelector('.timeline-bar')?.textContent).toBe('')
    expect(container.querySelector('.timeline-label-out')?.textContent).toBe('One day')
  })

  it('draws nothing for a missing or inverted window rather than a wrong picture', () => {
    expect(render(<ReleaseTimeline start="" end="2027-03-31" cycles={CYCLES} />).container.innerHTML).toBe('')
    cleanup()
    expect(render(<ReleaseTimeline start="2027-04-01" end="2027-03-31" cycles={CYCLES} />).container.innerHTML).toBe('')
  })
})
