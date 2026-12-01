import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { InfoTip } from './InfoTip.tsx'

/** The bubble the button controls. */
const bubble = (name: string) =>
  document.getElementById(screen.getByRole('button', { name }).getAttribute('aria-controls') ?? '')!

afterEach(cleanup)

describe('InfoTip', () => {
  it('is a named button that shows its text on click, in a live region, and hides it again', async () => {
    render(<InfoTip label="filters">Every condition must hold.</InfoTip>)
    const button = screen.getByRole('button', { name: 'About filters' })
    expect(button.getAttribute('aria-expanded')).toBe('false')
    expect(bubble('About filters').textContent).toBe('')
    expect(bubble('About filters').getAttribute('aria-live')).toBe('polite')
    expect(screen.queryByRole('status')).toBeNull()

    await userEvent.click(button)
    expect(button.getAttribute('aria-expanded')).toBe('true')
    expect(bubble('About filters').textContent).toBe('Every condition must hold.')

    await userEvent.click(button)
    expect(bubble('About filters').textContent).toBe('')
  })

  it('closes on Escape without letting the key reach a popover around it', async () => {
    const outer = vi.fn()
    document.addEventListener('keydown', outer)
    render(<InfoTip label="x">Text</InfoTip>)
    await userEvent.click(screen.getByRole('button', { name: 'About x' }))
    await userEvent.keyboard('{Escape}')
    expect(bubble('About x').textContent).toBe('')
    expect(outer).not.toHaveBeenCalled()
    document.removeEventListener('keydown', outer)
  })

  it('closes on a click elsewhere', async () => {
    render(
      <div>
        <InfoTip label="x">Text</InfoTip>
        <button type="button">elsewhere</button>
      </div>,
    )
    await userEvent.click(screen.getByRole('button', { name: 'About x' }))
    await userEvent.click(screen.getByRole('button', { name: 'elsewhere' }))
    expect(bubble('About x').textContent).toBe('')
  })

  it('inside a label, opening it does not toggle the checkbox', async () => {
    render(
      <label>
        <input type="checkbox" /> Exclude <InfoTip label="exclude">Text</InfoTip>
      </label>,
    )
    await userEvent.click(screen.getByRole('button', { name: 'About exclude' }))
    expect((screen.getByRole('checkbox') as HTMLInputElement).checked).toBe(false)
  })
})
