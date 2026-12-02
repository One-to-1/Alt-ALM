import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { EmptyState } from './EmptyState'

describe('EmptyState', () => {
  it('renders the title and hint, and hides the decorative mark from assistive technology', () => {
    const { container } = render(
      <EmptyState title="No record selected">
        <p>Pick a row.</p>
      </EmptyState>,
    )
    expect(screen.getByText('No record selected')).toBeTruthy()
    expect(screen.getByText('Pick a row.')).toBeTruthy()
    const mark = container.querySelector('svg')
    expect(mark?.getAttribute('aria-hidden')).toBe('true')
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('is a status region only when asked to be', () => {
    render(<EmptyState role="status" title="No defects match this filter" />)
    expect(screen.getByRole('status').textContent).toContain('No defects match this filter')
  })
})
