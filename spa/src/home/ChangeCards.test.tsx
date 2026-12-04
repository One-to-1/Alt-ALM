import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { ChangesCard, RecentCard } from './ChangeCards.tsx'
import { diff } from './changes.ts'

/** Changes since a check and the recent feed (P7b) - invented ids, names and times. */

function mark(collection: string, ids: string[], m: string | null, atMark: string[] = [], tracks = true) {
  return { collection, mark: m, atMark, ids, tracksModified: tracks, error: null }
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  window.localStorage.clear()
})

describe('diff', () => {
  it('added and deleted come from the ids; changed from the since-query, minus additions', () => {
    const before = mark('defects', ['1', '2', '3'], '2026-12-03 09:00:00')
    const now = mark('defects', ['1', '3', '4'], '2026-12-03 10:00:00')
    const d = diff(before, now, {
      total: 2,
      rows: [
        { id: '4', name: 'New one', lastModified: '2026-12-03 10:00:00' },
        { id: '3', name: 'Edited', lastModified: '2026-12-03 09:30:00' },
      ],
    })
    expect(d.added).toEqual(['4'])
    expect(d.deleted).toEqual(['2'])
    expect(d.changed.map((c) => c.id)).toEqual(['3'])
    expect(d.names.get('4')).toBe('New one')
    expect(d.capped).toBe(false)
  })

  it('⚠️ the row the mark was taken from is not a change when it still carries the marked second', () => {
    const before = mark('tests', ['5', '6'], '2026-12-03 09:00:00', ['5'])
    const d = diff(before, mark('tests', ['5', '6'], '2026-12-03 09:00:00'), {
      total: 2,
      rows: [
        { id: '5', name: 'a', lastModified: '2026-12-03 09:00:00' },
        { id: '6', name: 'b', lastModified: '2026-12-03 09:00:00' },
      ],
    })
    // 6 was at the mark second but NOT recorded as such: it changed within that second, after the mark was read.
    expect(d.changed.map((c) => c.id)).toEqual(['6'])
  })

  it('says when ALM matched more rows than it returned', () => {
    const d = diff(mark('runs', ['1'], 'T'), mark('runs', ['1'], 'T'), { total: 900, rows: [] })
    expect(d.capped).toBe(true)
  })

  it('an untracked collection still reports additions and deletions', () => {
    const d = diff(mark('req-traces', ['1', '2'], null, [], false), mark('req-traces', ['2', '3'], null, [], false), null)
    expect(d.tracksModified).toBe(false)
    expect(d.added).toEqual(['3'])
    expect(d.deleted).toEqual(['1'])
  })
})

describe('ChangesCard', () => {
  it('starts a check, then reports what moved since it', async () => {
    let round = 0
    const marks = [
      { project: 'D/P', readAt: '2026-12-04T05:00:00Z', collections: [mark('defects', ['1', '2'], '2026-12-03 09:00:00', ['2'])] },
      { project: 'D/P', readAt: '2026-12-04T05:10:00Z', collections: [mark('defects', ['2', '9'], '2026-12-04 01:00:00')] },
    ]
    const calls: string[] = []
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url)
        if (url.startsWith('/api/home/marker')) {
          const body = marks[Math.min(round++, 1)]
          return { ok: true, status: 200, json: async () => body }
        }
        return {
          ok: true,
          status: 200,
          json: async () => ({
            collection: 'defects',
            total: 1,
            rows: [{ id: '9', name: 'Login fails', lastModified: '2026-12-04 01:00:00' }],
            error: null,
          }),
        }
      }),
    )
    render(<ChangesCard project="D/P" />)
    await userEvent.click(screen.getByRole('button', { name: 'Start a check' }))
    await userEvent.click(await screen.findByRole('button', { name: 'Check now' }))

    const row = (await screen.findByRole('rowheader', { name: 'Defects' })).closest('tr')!
    const cells = within(row).getAllByRole('cell')
    expect(cells[0].textContent).toBe('1') // added: 9
    expect(cells[2].textContent).toBe('1') // deleted: 1
    expect(calls.some((c) => c.includes('since=2026-12-03%2009%3A00%3A00'))).toBe(true)
    // The marker survives a reload of the card.
    expect(window.localStorage.getItem('alt-alm.home.marker.D/P')).toContain('"defects"')
  })
})

describe('RecentCard', () => {
  it('merges every module into one list, newest first, in ALM time', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        ok: true,
        status: 200,
        json: async () => [
          { collection: 'defects', total: 1, rows: [{ id: '7', name: 'Older', lastModified: '2026-12-01 10:00:00' }], error: null },
          { collection: 'tests', total: 1, rows: [{ id: '3', name: 'Newer', lastModified: '2026-12-03 10:00:00' }], error: null },
        ],
      })),
    )
    render(<RecentCard project="D/P" />)
    const names = (await screen.findAllByRole('rowheader')).map((h) => h.textContent)
    expect(names).toEqual(['Newer', 'Older'])
  })
})
