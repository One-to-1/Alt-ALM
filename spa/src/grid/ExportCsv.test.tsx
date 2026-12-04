import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { GridColumn } from '../api/client.ts'
import { ExportCsv } from './ExportCsv.tsx'

/** Export CSV reads EVERY matching row, with the grid's filters and sort - invented rows. */

const cols = [{ name: 'name', label: 'Name', type: 'STRING' }] as unknown as GridColumn[]

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('ExportCsv', () => {
  it('pages through everything the filters match, then downloads one file', async () => {
    const urls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        urls.push(String(url))
        const start = Number(new URL(url, 'http://x').searchParams.get('start'))
        const rows =
          start === 1
            ? Array.from({ length: 500 }, (_, i) => ({ id: String(i), values: { name: [`r${i}`] }, childCount: 0, error: null }))
            : [{ id: 'x', values: { name: ['last'] }, childCount: 0, error: null }]
        return {
          ok: true,
          status: 200,
          json: async () => ({
            collection: 'tests', writable: true, columns: cols, rows,
            page: { rowsReturned: rows.length, reportedTotal: 0, mayHaveMore: start === 1 },
          }),
        }
      }),
    )
    const blobs: Blob[] = []
    vi.spyOn(URL, 'createObjectURL').mockImplementation((b) => {
      blobs.push(b as Blob)
      return 'blob:x'
    })
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => {})
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})

    render(<ExportCsv project="D/P" collection="tests" columns={cols} filters={{ status: 'Ready' }} sort="name" desc={false} />)
    await userEvent.click(screen.getByRole('button', { name: 'Export CSV' }))

    expect(urls).toHaveLength(2)
    expect(urls[0]).toContain('filter=status%3AReady')
    expect(urls[1]).toContain('start=501')
    expect(click).toHaveBeenCalledTimes(1)
    const text = await blobs[0].text()
    expect(text.split('\r\n').filter(Boolean)).toHaveLength(502) // header + 501 rows
  })
})
