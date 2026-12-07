import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, render } from '@testing-library/react'
import type { GridColumn } from '../api/client.ts'
import { renderCell } from './renderers.tsx'

/** Status in the grids (critique 2026-12-04): the detail pane's badge, chosen by the column's own label. */

function column(label: string, type: GridColumn['type'] = 'LOOKUP_LIST'): GridColumn {
  return { name: label.toLowerCase(), label, type, listId: 7, multiValue: false } as GridColumn
}

afterEach(cleanup)

describe('status cells', () => {
  it('a status column renders badges whose tone follows the word', () => {
    const { container } = render(<>{renderCell(column('Status'), ['Failed'])}</>)
    const badge = container.querySelector('.badge')
    expect(badge?.textContent).toBe('Failed')
    expect(badge?.className).toContain('badge-error')
  })

  it('a value the vocabulary does not know is a neutral badge, never a guessed tone', () => {
    const { container } = render(<>{renderCell(column('Bug Status'), ['Deferred'])}</>)
    const badge = container.querySelector('.badge')
    expect(badge?.textContent).toBe('Deferred')
    expect(badge?.className).toBe('badge badge-status')
  })

  it('the same word in a column that is not a status stays plain text', () => {
    const { container } = render(<>{renderCell(column('Result Category'), ['Passed'])}</>)
    expect(container.querySelector('.badge')).toBeNull()
    expect(container.textContent).toBe('Passed')
  })
})

describe('status cells - list fields only', () => {
  it('a free-text field labelled "status" is not a status column', () => {
    const { container } = render(<>{renderCell(column('Dependencies status', 'STRING'), ['N'])}</>)
    expect(container.querySelector('.badge')).toBeNull()
  })
})
