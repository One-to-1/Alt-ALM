import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { ModuleRail } from './ModuleRail.tsx'

/** The rail's first test (P4a S8): panels open by key, and the honesty badges still render. */

const RAIL = {
  groups: [
    {
      name: 'Requirements',
      items: [
        { key: 'requirements', label: 'Requirements', collection: 'requirements', reach: 'READABLE', reason: '' },
        { key: 'business-models', label: 'Business Models', collection: 'bpm-folders', reach: 'BUILDABLE', reason: 'half a module' },
      ],
    },
    {
      name: 'Tools',
      items: [{ key: 'generator', label: 'Record Generator', collection: '', reach: 'READABLE', reason: '' }],
    },
  ],
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

function serveRail() {
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValue({ ok: true, status: 200, json: async () => RAIL }),
  )
}

describe('ModuleRail', () => {
  it('the generator entry is a button that selects by its key', async () => {
    serveRail()
    const onSelect = vi.fn()
    render(<ModuleRail active="requirements" rendered={['requirements', 'generator']} onSelect={onSelect} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Record Generator' }))
    expect(onSelect).toHaveBeenCalledWith('generator')
  })

  it('marks the open panel as the current page', async () => {
    serveRail()
    render(<ModuleRail active="generator" rendered={['requirements', 'generator']} onSelect={() => {}} />)
    const btn = await screen.findByRole('button', { name: 'Record Generator' })
    expect(btn.getAttribute('aria-current')).toBe('page')
  })

  it('a BUILDABLE entry still shows "not yet" and is not a button', async () => {
    serveRail()
    render(<ModuleRail active="requirements" rendered={['requirements', 'generator']} onSelect={() => {}} />)
    await screen.findByRole('button', { name: 'Requirements' })
    expect(screen.queryByRole('button', { name: /Business Models/ })).toBeNull()
    expect(screen.getByText('not yet')).not.toBeNull()
  })

  it('without the panel in `rendered`, the generator entry is not navigable', async () => {
    serveRail()
    render(<ModuleRail active="requirements" rendered={['requirements']} onSelect={() => {}} />)
    await screen.findByRole('button', { name: 'Requirements' })
    expect(screen.queryByRole('button', { name: 'Record Generator' })).toBeNull()
  })

  it('gives each known module a glyph, hidden from the accessible name, and an unknown key an empty slot', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue({
        ok: true,
        status: 200,
        json: async () => ({
          groups: [{ name: '', items: [
            ...RAIL.groups[0].items,
            { key: 'something-new', label: 'Something New', collection: '', reach: 'NO_API', reason: 'x' },
          ] }],
        }),
      }),
    )
    render(<ModuleRail active="requirements" rendered={['requirements']} onSelect={() => {}} />)
    const btn = await screen.findByRole('button', { name: 'Requirements' })
    expect(btn.querySelector('svg.rail-module-icon')?.getAttribute('aria-hidden')).toBe('true')
    const unknown = screen.getByText('Something New').closest('.rail-module')
    expect(unknown?.querySelector('svg')).toBeNull()
    expect(unknown?.querySelector('span.rail-module-icon')).not.toBeNull()
  })
})

describe('ModuleRail keyboard', () => {
  it('only the current module is a Tab stop; the arrows move between the ones that open', async () => {
    serveRail()
    render(<ModuleRail active="generator" rendered={['requirements', 'generator']} onSelect={vi.fn()} />)
    const generator = await screen.findByRole('button', { name: 'Record Generator' })
    const requirements = screen.getByRole('button', { name: 'Requirements' })
    expect(generator.tabIndex).toBe(0)
    expect(requirements.tabIndex).toBe(-1)
    generator.focus()
    await userEvent.keyboard('{ArrowUp}')
    expect(document.activeElement).toBe(requirements)
    await userEvent.keyboard('{End}')
    expect(document.activeElement).toBe(generator)
  })
})
