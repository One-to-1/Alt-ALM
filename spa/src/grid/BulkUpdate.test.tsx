import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { FieldType, GridColumn, GridRow } from '../api/client.ts'
import { BulkUpdate } from './BulkUpdate.tsx'

/**
 * Bulk update (#106). No bulk endpoint exists (probe 29), so this is a loop of single writes: each
 * row has its own baseline and its own outcome, nothing is retried, and a stop leaves exactly the
 * reported rows changed.
 */

const col = (name: string, label: string, type: FieldType = 'STRING'): GridColumn =>
  ({ name, label, type, listId: 0, multiValue: false, onDetailsForm: true, writable: true, choiceSource: 'NONE' }) as unknown as GridColumn

const COLUMNS = [col('id', 'ID', 'NUMBER'), col('name', 'Name'), col('priority', 'Priority'), col('description', 'Description', 'MEMO')]

const ROWS: GridRow[] = [
  { id: '1', values: { name: ['one'], priority: ['Low'] }, childCount: 0, error: null },
  { id: '2', values: { name: ['two'], priority: ['High'] }, childCount: 0, error: null },
  { id: '3', values: { name: ['three'], priority: [] }, childCount: 0, error: null },
]

const answer = (status: number, outcome: string, extra: Record<string, unknown> = {}) => ({
  status,
  body: { outcome, id: null, verified: false, retried: false, errorId: '', detail: outcome.toLowerCase(), problems: [], ...extra },
})

/** Choices read answers empty; each PUT takes the next queued answer. */
function serve(...writes: Array<{ status: number; body: unknown }>) {
  const puts: Array<{ url: string; body: unknown }> = []
  const queue = [...writes]
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (init?.method === 'PUT') {
        puts.push({ url, body: JSON.parse(String(init.body)) })
        const next = queue.shift() ?? answer(200, 'COMMITTED')
        return { ok: next.status < 400, status: next.status, json: async () => next.body }
      }
      return { ok: true, status: 200, json: async () => ({}) }
    }),
  )
  return puts
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

async function setPriority(value: string) {
  await userEvent.selectOptions(screen.getByLabelText('Field'), 'priority')
  await userEvent.type(screen.getByLabelText('New value'), value)
}

describe('BulkUpdate', () => {
  it('writes each row on its own, in order, with THAT row’s shown value as its baseline', async () => {
    const puts = serve()
    const onFinished = vi.fn()
    render(<BulkUpdate project="D/P" collection="defects" columns={COLUMNS} rows={ROWS} onFinished={onFinished} onClose={() => {}} />)
    await setPriority('Medium')
    await userEvent.click(screen.getByRole('button', { name: 'Update 3 records' }))

    await waitFor(() => expect(onFinished).toHaveBeenCalledOnce())
    expect(puts.map((p) => p.url)).toEqual([
      '/api/records/defects/1?project=D%2FP',
      '/api/records/defects/2?project=D%2FP',
      '/api/records/defects/3?project=D%2FP',
    ])
    expect(puts.map((p) => p.body)).toEqual([
      { fields: { priority: 'Medium' }, expectedValues: { priority: 'Low' } },
      { fields: { priority: 'Medium' }, expectedValues: { priority: 'High' } },
      { fields: { priority: 'Medium' }, expectedValues: { priority: '' } },
    ])
    expect(screen.getByRole('status').textContent).toBe('3 updated.')
  })

  it('does not offer memo fields, ids or read-only fields', async () => {
    serve()
    render(<BulkUpdate project="D/P" collection="defects" columns={COLUMNS} rows={ROWS} onFinished={() => {}} onClose={() => {}} />)
    const options = [...(screen.getByLabelText('Field') as HTMLSelectElement).options].map((o) => o.value)
    expect(options).toEqual(['', 'name', 'priority'])
  })

  it('⚠️ an unknown row is reported and NOT retried; the loop goes on; conflicts and refusals say why', async () => {
    const puts = serve(
      answer(502, 'UNKNOWN'),
      answer(409, 'CONFLICT'),
      answer(400, 'REJECTED', { detail: 'Priority is not a valid value' }),
    )
    render(<BulkUpdate project="D/P" collection="defects" columns={COLUMNS} rows={ROWS} onFinished={() => {}} onClose={() => {}} />)
    await setPriority('Medium')
    await userEvent.click(screen.getByRole('button', { name: 'Update 3 records' }))

    await screen.findByText(/0 updated/)
    expect(puts).toHaveLength(3)
    const results = screen.getByRole('list', { name: 'Result per record' }).textContent ?? ''
    expect(results).toMatch(/Unknown — ALM reported an error; check this record/)
    expect(results).toMatch(/someone changed this record/)
    expect(results).toMatch(/Refused: Priority is not a valid value/)
    expect(screen.getByRole('status').textContent).toBe('0 updated, 2 not updated, 1 unknown.')
    expect(screen.getByText(/do not repeat the update blindly/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: /retry|try again/i })).toBeNull()
  })

  it('Stop ends the loop after the record in flight, and says how many were never attempted', async () => {
    let release: () => void = () => {}
    const gate = new Promise<void>((resolve) => {
      release = resolve
    })
    const puts: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (init?.method === 'PUT') {
          puts.push(url)
          await gate
          return { ok: true, status: 200, json: async () => answer(200, 'COMMITTED').body }
        }
        return { ok: true, status: 200, json: async () => ({}) }
      }),
    )
    render(<BulkUpdate project="D/P" collection="defects" columns={COLUMNS} rows={ROWS} onFinished={() => {}} onClose={() => {}} />)
    await setPriority('Medium')
    await userEvent.click(screen.getByRole('button', { name: 'Update 3 records' }))
    await userEvent.click(await screen.findByRole('button', { name: 'Stop after this record' }))
    release()

    await screen.findByText(/1 updated, 2 not attempted \(stopped\)\./)
    expect(puts).toHaveLength(1)
  })

  it('an empty value is announced as clearing the field before anything is sent', async () => {
    serve()
    render(<BulkUpdate project="D/P" collection="defects" columns={COLUMNS} rows={ROWS} onFinished={() => {}} onClose={() => {}} />)
    await userEvent.selectOptions(screen.getByLabelText('Field'), 'priority')
    expect(screen.getByRole('button', { name: 'Clear Priority on 3 records' })).toBeTruthy()
  })
})
