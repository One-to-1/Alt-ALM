import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { SettingsMenu } from './SettingsMenu.tsx'

/** The top bar's appearance controls behind one cog (user, 2026-12-09). */

function setup(over: Partial<Parameters<typeof SettingsMenu>[0]> = {}) {
  const props = {
    theme: 'system' as const,
    onTheme: vi.fn(),
    surface: 'glass' as const,
    onSurface: vi.fn(),
    noGlass: false,
    density: 'compact' as const,
    onDensity: vi.fn(),
    onShortcuts: vi.fn(),
    ...over,
  }
  render(<SettingsMenu {...props} />)
  return props
}

afterEach(cleanup)

describe('SettingsMenu', () => {
  it('is one closed cog until pressed', async () => {
    setup()
    const cog = screen.getByRole('button', { name: 'Settings' })
    expect(cog.getAttribute('aria-expanded')).toBe('false')
    expect(screen.queryByRole('dialog')).toBeNull()
    await userEvent.click(cog)
    expect(cog.getAttribute('aria-expanded')).toBe('true')
    expect(screen.getByRole('dialog', { name: 'Settings' })).toBeTruthy()
  })

  it('shows the current choices pressed and reports a new one', async () => {
    const p = setup()
    await userEvent.click(screen.getByRole('button', { name: 'Settings' }))
    expect(screen.getByRole('button', { name: 'System' }).getAttribute('aria-pressed')).toBe('true')
    expect(screen.getByRole('button', { name: 'Compact' }).getAttribute('aria-pressed')).toBe('true')
    await userEvent.click(screen.getByRole('button', { name: 'Dark' }))
    await userEvent.click(screen.getByRole('button', { name: 'Solid' }))
    await userEvent.click(screen.getByRole('button', { name: 'Condensed' }))
    expect(p.onTheme).toHaveBeenCalledWith('dark')
    expect(p.onSurface).toHaveBeenCalledWith('solid')
    expect(p.onDensity).toHaveBeenCalledWith('condensed')
  })

  it('says why the pane style cannot change when glass is unavailable', async () => {
    setup({ noGlass: true })
    await userEvent.click(screen.getByRole('button', { name: 'Settings' }))
    const solid = screen.getByRole('button', { name: 'Solid' }) as HTMLButtonElement
    expect(solid.disabled).toBe(true)
    expect(solid.getAttribute('aria-pressed')).toBe('true')
    expect(screen.getByText(/reduced transparency/)).toBeTruthy()
  })

  it('opens the shortcut sheet and closes itself', async () => {
    const p = setup()
    await userEvent.click(screen.getByRole('button', { name: 'Settings' }))
    await userEvent.click(screen.getByRole('button', { name: /Keyboard shortcuts/ }))
    expect(p.onShortcuts).toHaveBeenCalled()
    expect(screen.queryByRole('dialog')).toBeNull()
  })

  it('Esc closes it and returns focus to the cog', async () => {
    setup()
    const cog = screen.getByRole('button', { name: 'Settings' })
    await userEvent.click(cog)
    await userEvent.keyboard('{Escape}')
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(document.activeElement).toBe(cog)
  })
})
