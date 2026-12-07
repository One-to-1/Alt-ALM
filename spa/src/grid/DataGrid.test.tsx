import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { DataGrid } from './DataGrid.tsx'

/** The grid's bulk selection (#106) and its host-owned sort (#156). */

function grid(writable: boolean) {
  return {
    collection: 'defects',
    writable,
    columns: [
      { name: 'id', label: 'ID', type: 'NUMBER', listId: 0, multiValue: false, onDetailsForm: true, writable: false },
      { name: 'name', label: 'Name', type: 'STRING', listId: 0, multiValue: false, onDetailsForm: true, writable: true },
    ],
    rows: [
      { id: '1', values: { id: ['1'], name: ['one'] }, childCount: 0, error: null },
      { id: '2', values: { id: ['2'], name: ['two'] }, childCount: 0, error: null },
    ],
    page: { rowsReturned: 2, reportedTotal: 2, mayHaveMore: false },
  }
}

function serve(writable: boolean) {
  const urls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      urls.push(url)
      return { ok: true, status: 200, json: async () => (url.startsWith('/api/choices') ? {} : grid(writable)) }
    }),
  )
  return urls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('DataGrid bulk selection', () => {
  it('ticking rows does not open them, and offers "Update selected…"', async () => {
    serve(true)
    const onSelectRow = vi.fn()
    render(<DataGrid project="D/P" collection="defects" onSelectRow={onSelectRow} bulkEditable />)
    await userEvent.click(await screen.findByRole('checkbox', { name: 'Select one' }))
    await userEvent.click(screen.getByRole('checkbox', { name: 'Select two' }))

    expect(onSelectRow).not.toHaveBeenCalled()
    expect(screen.getByRole('region', { name: 'Selection' }).textContent).toContain('2 selected')
    await userEvent.click(screen.getByRole('button', { name: 'Update selected…' }))
    expect(screen.getByRole('region', { name: 'Update selected records' }).textContent).toContain(
      'Update 2 selected records',
    )
  })

  it('select-all ticks every row on the page', async () => {
    serve(true)
    render(<DataGrid project="D/P" collection="defects" bulkEditable />)
    await userEvent.click(await screen.findByRole('checkbox', { name: 'Select every record on this page' }))
    expect((screen.getByRole('checkbox', { name: 'Select one' }) as HTMLInputElement).checked).toBe(true)
    expect((screen.getByRole('checkbox', { name: 'Select two' }) as HTMLInputElement).checked).toBe(true)
  })

  it('no checkboxes on a project that is not writable', async () => {
    serve(false)
    render(<DataGrid project="D/P" collection="defects" bulkEditable />)
    await screen.findByText('one')
    expect(screen.queryByRole('checkbox')).toBeNull()
  })

  it('a host-owned sort is sent as given and a header click is reported, not applied', async () => {
    const urls = serve(true)
    const onSortChange = vi.fn()
    render(<DataGrid project="D/P" collection="defects" sort="name" desc onSortChange={onSortChange} />)
    await screen.findByText('one')
    expect(urls[0]).toContain('sort=name')
    expect(urls[0]).toContain('desc=true')
    await userEvent.click(screen.getByRole('button', { name: /Name/ }))
    expect(onSortChange).toHaveBeenCalledWith('name', false)
  })
})

describe('DataGrid keyboard', () => {
  it('one row is in the Tab order, and the arrows move focus then the selection', async () => {
    serve(false)
    const onSelectRow = vi.fn()
    render(<DataGrid project="D/P" collection="defects" onSelectRow={onSelectRow} selectedId="1" />)
    const one = (await screen.findByText('one')).closest('tr') as HTMLTableRowElement
    const two = screen.getByText('two').closest('tr') as HTMLTableRowElement
    expect(one.tabIndex).toBe(0)
    expect(two.tabIndex).toBe(-1)

    one.focus()
    await userEvent.keyboard('{ArrowDown}')
    expect(document.activeElement).toBe(two)
    // The selection follows a beat later, flagged as browsing (no Back step).
    await vi.waitFor(() => expect(onSelectRow).toHaveBeenCalledWith('2', 'keys'))

    await userEvent.keyboard('{Home}')
    expect(document.activeElement).toBe(one)
    await userEvent.keyboard('{ArrowUp}') // already first: stays
    expect(document.activeElement).toBe(one)
  })
})
