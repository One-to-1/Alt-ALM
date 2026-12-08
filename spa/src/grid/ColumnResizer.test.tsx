import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import { ColumnResizer, SizedColumns } from './ColumnResizer.tsx'
import { useColumnWidths } from './columnWidths.ts'

function Table({ storageKey = 'P.defects.grid' }: { storageKey?: string }) {
  const sizing = useColumnWidths(storageKey)
  const names = ['name', 'owner']
  return (
    <table ref={sizing.tableRef} {...sizing.tableProps(names)}>
      <SizedColumns sizing={sizing} names={names} trailing />
      <thead>
        <tr>
          {names.map((n) => (
            <th key={n} data-col={n}>
              {n}
              <ColumnResizer sizing={sizing} name={n} label={n} />
            </th>
          ))}
          <th />
        </tr>
      </thead>
    </table>
  )
}

beforeEach(() => {
  // jsdom lays nothing out: every column is drawn 100px wide.
  vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue({ width: 100 } as DOMRect)
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  window.localStorage.clear()
})

describe('column resizing', () => {
  it('fits content until the first resize, then freezes every column and saves the widths', () => {
    const { container } = render(<Table />)
    const table = container.querySelector('table')!
    expect(table.className).toBe('')
    expect(container.querySelector('colgroup')).toBeNull()

    fireEvent.keyDown(screen.getByRole('separator', { name: 'Resize name' }), { key: 'ArrowRight' })
    expect(table.className).toBe('is-sized')
    const cols = [...container.querySelectorAll('col')].map((c) => c.style.width)
    expect(cols).toEqual(['116px', '100px', ''])
    expect(table.style.width).toBe('216px')
    expect(screen.getByRole('separator', { name: 'Resize name' }).getAttribute('aria-valuenow')).toBe('116')
    expect(JSON.parse(window.localStorage.getItem('alt-alm.colwidths.P.defects.grid')!)).toEqual({ name: 116, owner: 100 })
  })

  it('drags, never below the minimum, and does not sort through the header', () => {
    const { container } = render(<Table />)
    const handle = screen.getByRole('separator', { name: 'Resize owner' })
    fireEvent.pointerDown(handle, { button: 0, clientX: 100, pointerId: 1 })
    fireEvent.pointerMove(handle, { clientX: 250, pointerId: 1 })
    fireEvent.pointerUp(handle, { clientX: 252, pointerId: 1 })
    expect(container.querySelectorAll('col')[1].style.width).toBe('252px')
    fireEvent.keyDown(handle, { key: 'ArrowLeft', shiftKey: true })
    fireEvent.keyDown(handle, { key: 'ArrowLeft', shiftKey: true })
    fireEvent.keyDown(handle, { key: 'ArrowLeft', shiftKey: true })
    fireEvent.keyDown(handle, { key: 'ArrowLeft', shiftKey: true })
    expect(container.querySelectorAll('col')[1].style.width).toBe('48px')
  })

  it('double-click returns to fitting content and forgets the widths; each key keeps its own', () => {
    window.localStorage.setItem('alt-alm.colwidths.P.defects.grid', JSON.stringify({ name: 300 }))
    const { container, rerender } = render(<Table />)
    expect(container.querySelector('col')!.style.width).toBe('300px')
    rerender(<Table storageKey="P.tests.grid" />)
    expect(container.querySelector('colgroup')).toBeNull()
    rerender(<Table />)
    fireEvent.doubleClick(screen.getByRole('separator', { name: 'Resize name' }))
    expect(container.querySelector('colgroup')).toBeNull()
    expect(window.localStorage.getItem('alt-alm.colwidths.P.defects.grid')).toBeNull()
  })
})
