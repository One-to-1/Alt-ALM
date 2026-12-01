import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { useState } from 'react'
import type { GridColumn, GroupBucket } from '../api/client.ts'
import { GroupBar } from './GroupBar.tsx'

/** The grid's Group By, nested up to three levels (#157). */

const col = (name: string, label: string): GridColumn =>
  ({ name, label, type: 'LOOKUP_LIST', listId: 0, multiValue: false, onDetailsForm: true, groupable: true }) as GridColumn

const COLUMNS = [col('status', 'Status'), col('type-id', 'Type'), col('owner', 'Owner'), col('priority', 'Priority')]

const bucket = (value: string, size: number, children: GroupBucket[] = []): GroupBucket => ({
  value,
  label: value || '(none)',
  size,
  expression: '',
  drill: value === '' ? '""' : value,
  children,
})

const NEST = [
  bucket('Open', 3, [bucket('Folder', 1), bucket('Functional', 2)]),
  bucket('Closed', 5, [bucket('', 5)]),
]

function serve() {
  const urls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      urls.push(url)
      return { ok: true, status: 200, json: async () => NEST }
    }),
  )
  return urls
}

function Host({ seen }: { seen: { fields: string[]; values: string[] }[] }) {
  const [fields, setFields] = useState<string[]>([])
  const [values, setValues] = useState<string[]>([])
  return (
    <GroupBar
      project="D/P"
      collection="requirements"
      columns={COLUMNS}
      fields={fields}
      onFields={(f) => {
        setFields(f)
        seen.push({ fields: f, values })
      }}
      values={values}
      onValues={(v) => {
        setValues(v)
        seen.push({ fields, values: v })
      }}
    />
  )
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('GroupBar', () => {
  it('asks once for the whole nest, comma-separated, and offers a next level only after the one before', async () => {
    const urls = serve()
    render(<Host seen={[]} />)
    expect(screen.getAllByRole('combobox')).toHaveLength(1)
    await userEvent.selectOptions(screen.getAllByRole('combobox')[0], 'status')
    await userEvent.selectOptions(screen.getAllByRole('combobox')[1], 'type-id')
    await screen.findByRole('group', { name: 'Groups by Status' })
    expect(urls.at(-1)).toBe('/api/groups/requirements/status,type-id?project=D%2FP')
    // a field used above is not offered again below
    const second = [...(screen.getAllByRole('combobox')[1] as HTMLSelectElement).options].map((o) => o.value)
    expect(second).not.toContain('status')
  })

  it('drilling picks a group per level from data already loaded, biggest first, and All steps back out', async () => {
    const urls = serve()
    const seen: { fields: string[]; values: string[] }[] = []
    render(<Host seen={seen} />)
    await userEvent.selectOptions(screen.getAllByRole('combobox')[0], 'status')
    await userEvent.selectOptions(screen.getAllByRole('combobox')[1], 'type-id')
    const top = await screen.findByRole('group', { name: 'Groups by Status' })
    expect([...top.querySelectorAll('button')].map((b) => b.textContent)).toEqual(['All8', 'Closed5', 'Open3'])
    const asked = urls.length

    await userEvent.click(screen.getByRole('button', { name: /^Open/ }))
    const inner = screen.getByRole('group', { name: 'Groups by Type' })
    expect([...inner.querySelectorAll('button')].map((b) => b.textContent)).toEqual(['All3', 'Functional2', 'Folder1'])
    await userEvent.click(screen.getByRole('button', { name: /^Functional/ }))
    expect(seen.at(-1)?.values).toEqual(['Open', 'Functional'])
    expect(urls.length).toBe(asked)

    // All on the inner row keeps the outer choice
    await userEvent.click(inner.querySelector('button')!)
    expect(seen.at(-1)?.values).toEqual(['Open'])
  })

  it('an empty group drills with "" — a real is-empty test (probe 47)', async () => {
    serve()
    const seen: { fields: string[]; values: string[] }[] = []
    render(<Host seen={seen} />)
    await userEvent.selectOptions(screen.getAllByRole('combobox')[0], 'status')
    await userEvent.selectOptions(screen.getAllByRole('combobox')[1], 'type-id')
    await userEvent.click(await screen.findByRole('button', { name: /^Closed/ }))
    await userEvent.click(screen.getByRole('button', { name: /^\(none\)/ }))
    expect(seen.at(-1)?.values).toEqual(['Closed', '""'])
  })

  it('stops at three levels, and changing an outer field drops everything below it', async () => {
    serve()
    const seen: { fields: string[]; values: string[] }[] = []
    render(<Host seen={seen} />)
    await userEvent.selectOptions(screen.getAllByRole('combobox')[0], 'status')
    await userEvent.selectOptions(screen.getAllByRole('combobox')[1], 'type-id')
    await userEvent.selectOptions(screen.getAllByRole('combobox')[2], 'owner')
    expect(screen.getAllByRole('combobox')).toHaveLength(3)

    await userEvent.click(await screen.findByRole('button', { name: /^Open/ }))
    await userEvent.selectOptions(screen.getAllByRole('combobox')[1], 'priority')
    expect(seen.at(-2)?.fields).toEqual(['status', 'priority'])
    // the outer group choice survives; nothing below the changed level does
    expect(seen.at(-1)?.values).toEqual(['Open'])
  })
})
