import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { AlmFavorites } from './AlmFavorites.tsx'
import type { GridColumn } from '../api/client.ts'

const col = (name: string) => ({ name, label: name, type: 'STRING' }) as unknown as GridColumn

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('AlmFavorites', () => {
  it('applies a favorite as filters, sort and columns - only fields this grid has', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue({
      ok: true,
      status: 200,
      json: async () => [{ id: '7', name: 'Open high', filters: { status: 'Open', gone: 'x', priority: 'a;b' },
        sort: 'id', desc: true, columns: ['id', 'gone', 'name'], unsentFilters: ['severity'] }],
    }))
    const onApply = vi.fn()
    render(<AlmFavorites project="D/P" collection="defects" columns={['id', 'name', 'status', 'priority'].map(col)} onApply={onApply} />)
    const select = await waitFor(() => screen.getByLabelText('Apply an ALM favorite') as HTMLSelectElement)
    fireEvent.change(select, { target: { value: '7' } })
    expect(onApply).toHaveBeenCalledWith({ filters: { status: 'Open' }, sort: 'id', desc: true }, ['id', 'name'])
    // Skipped fields are named, never dropped silently: 'gone' (filter + column) and 'priority' (a forbidden char).
    // ...and 'severity', an ALM expression the BFF said it cannot send.
    expect(screen.getByRole('status').textContent).toContain('3 fields from the favorite skipped')
    expect(screen.getByRole('status').getAttribute('title')).toBe('severity, gone, priority')
  })

  it('renders nothing when the module has no favorites', async () => {
    const fetchMock = vi.fn().mockResolvedValue({ ok: true, status: 200, json: async () => [] })
    vi.stubGlobal('fetch', fetchMock)
    const { container } = render(<AlmFavorites project="D/P" collection="defects" columns={[]} onApply={vi.fn()} />)
    await waitFor(() => expect(fetchMock).toHaveBeenCalled())
    expect(container.innerHTML).toBe('')
  })
})
