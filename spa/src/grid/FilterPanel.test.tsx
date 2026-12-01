import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import type { FieldType, GridColumn } from '../api/client.ts'
import { FilterPanel } from './FilterPanel.tsx'
import type { GridView } from './viewState.ts'
import { EMPTY_VIEW, serializeView } from './viewState.ts'

/** The grid's Filter panel (#154) and its copy/paste (#158). */

const col = (name: string, label: string, type: FieldType = 'STRING'): GridColumn =>
  ({ name, label, type, listId: 0, multiValue: false, onDetailsForm: true }) as GridColumn

const COLUMNS = [col('id', 'Defect ID', 'NUMBER'), col('status', 'Status', 'LOOKUP_LIST'), col('description', 'Description', 'MEMO')]

/** The panel with a real parent holding the view, so changes render; every change is recorded. */
function Host({ initial = EMPTY_VIEW, changes }: { initial?: GridView; changes: GridView[] }) {
  const [view, setView] = useState(initial)
  return (
    <FilterPanel
      collection="defects"
      columns={COLUMNS}
      view={view}
      onChange={(next) => {
        changes.push(next)
        setView(next)
      }}
    />
  )
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

async function openPanel() {
  await userEvent.click(screen.getByRole('button', { name: /Filter/ }))
}

describe('FilterPanel', () => {
  it('adds a field filter, shows it, and counts it on the button', async () => {
    const changes: GridView[] = []
    render(<Host changes={changes} />)
    await openPanel()
    await userEvent.selectOptions(screen.getByLabelText('Field'), 'status')
    await userEvent.type(screen.getByLabelText('Value'), 'Not Completed')
    await userEvent.click(screen.getByRole('button', { name: 'Add' }))

    expect(changes.at(-1)?.filters).toEqual({ status: 'Not Completed' })
    expect(screen.getByRole('list', { name: 'Active filters' }).textContent).toContain('Not Completed')
    expect(screen.getByRole('button', { name: /Filter/ }).textContent).toContain('1')
  })

  it('does not offer memo fields', async () => {
    render(<Host changes={[]} />)
    await openPanel()
    const options = [...(screen.getByLabelText('Field') as HTMLSelectElement).options].map((o) => o.value)
    expect(options).toEqual(['', 'id', 'status'])
  })

  it("⚠️ refuses a value ALM's grammar cannot carry, before it reaches the grid", async () => {
    render(<Host changes={[]} />)
    await openPanel()
    await userEvent.selectOptions(screen.getByLabelText('Field'), 'status')
    await userEvent.type(screen.getByLabelText('Value'), 'a;b')
    expect(screen.getByText(/no way to search for “;”/)).toBeTruthy()
    expect((screen.getByRole('button', { name: 'Add' }) as HTMLButtonElement).disabled).toBe(true)
  })

  it('removes one filter, and Clear all removes the rest', async () => {
    const changes: GridView[] = []
    render(<Host initial={{ filters: { status: 'Open', id: '7' }, sort: 'id', desc: false }} changes={changes} />)
    await openPanel()
    await userEvent.click(screen.getByRole('button', { name: 'Remove the Status filter' }))
    expect(changes.at(-1)?.filters).toEqual({ id: '7' })
    await userEvent.click(screen.getByRole('button', { name: 'Clear all' }))
    expect(changes.at(-1)?.filters).toEqual({})
  })

  it('copies the settings to the clipboard as tagged JSON', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } })
    const view = { filters: { status: 'Open' }, sort: 'id', desc: true }
    render(<Host initial={view} changes={[]} />)
    await openPanel()
    fireEvent.click(screen.getByRole('button', { name: 'Copy settings' }))
    await screen.findByText(/Filter settings copied/)
    expect(writeText).toHaveBeenCalledWith(serializeView('defects', view))
  })

  it('when the clipboard is refused, shows the text to copy by hand', async () => {
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText: vi.fn().mockRejectedValue(new Error('denied')) } })
    render(<Host initial={{ filters: { status: 'Open' }, sort: 'id', desc: false }} changes={[]} />)
    await openPanel()
    fireEvent.click(screen.getByRole('button', { name: 'Copy settings' }))
    const box = (await screen.findByLabelText(/copy this text/)) as HTMLTextAreaElement
    expect(JSON.parse(box.value)).toMatchObject({ altAlmView: 1, module: 'defects', filters: { status: 'Open' } })
  })

  it('pastes settings, naming any filter this project cannot apply', async () => {
    const changes: GridView[] = []
    render(<Host changes={changes} />)
    await openPanel()
    await userEvent.click(screen.getByRole('button', { name: 'Paste settings…' }))
    const pasted = serializeView('defects', { filters: { status: 'Open', 'user-07': 'x' }, sort: 'status', desc: true })
    fireEvent.change(screen.getByLabelText('Paste copied filter settings'), { target: { value: pasted } })
    await userEvent.click(screen.getByRole('button', { name: 'Apply' }))

    expect(changes.at(-1)).toEqual({ filters: { status: 'Open' }, sort: 'status', desc: true })
    expect(screen.getByRole('status').textContent).toMatch(/Left out user-07/)
  })

  it('refuses a paste from another module and changes nothing', async () => {
    const changes: GridView[] = []
    render(<Host changes={changes} />)
    await openPanel()
    await userEvent.click(screen.getByRole('button', { name: 'Paste settings…' }))
    fireEvent.change(screen.getByLabelText('Paste copied filter settings'), {
      target: { value: serializeView('tests', EMPTY_VIEW) },
    })
    await userEvent.click(screen.getByRole('button', { name: 'Apply' }))
    expect(screen.getByRole('alert').textContent).toMatch(/for tests, not defects/)
    expect(changes).toHaveLength(0)
  })
})
