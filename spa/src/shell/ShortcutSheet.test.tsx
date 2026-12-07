import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { ShortcutSheet } from './ShortcutSheet.tsx'

afterEach(cleanup)

describe('ShortcutSheet', () => {
  it('is a modal dialog that takes focus, keeps it, and closes on Esc', async () => {
    const onClose = vi.fn()
    render(<ShortcutSheet onClose={onClose} />)
    expect(screen.getByRole('dialog', { name: 'Keyboard shortcuts' })).toBeTruthy()
    const close = screen.getByRole('button', { name: 'Close' })
    expect(document.activeElement).toBe(close)
    await userEvent.tab()
    expect(document.activeElement).toBe(close)
    await userEvent.keyboard('{Escape}')
    expect(onClose).toHaveBeenCalled()
  })
})
