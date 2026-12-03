import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { DashboardPanel } from './DashboardPanel.tsx'

/** ALM's Dashboard View over REST (probe 65): a page is a grid of analysis items. */

const PUBLIC = { id: '1001', name: 'Public', parentId: '-1', isPublic: true, owner: null, logicalName: 'hp.analysis.public' }
const PRIVATE = {
  id: '1002', name: 'Private', parentId: '-1', isPublic: false, owner: null, logicalName: 'hp.analysis.private',
}
const MENU = {
  id: '1015', name: 'Defects menu', parentId: '-1', isPublic: true, owner: null,
  logicalName: 'hp.qc.defect-main-analysis-menu',
}

function page(id: string, name: string, parentId = '1001') {
  return { id, name, title: null, parentId, isPublic: true, owner: null, lastModified: null }
}

const DETAIL = {
  page: { ...page('1001', 'Health'), title: 'Project health' },
  description: '<html><body><p>Where things stand.</p></body></html>',
  cells: [
    { id: '1', analysisItemId: '11', row: 0, column: 0, width: 1, height: 1, name: 'Age', subType: 'AgeGraph' },
    { id: '2', analysisItemId: '12', row: 0, column: 1, width: 1, height: 1, name: 'By status', subType: 'SummaryGraph' },
    { id: '3', analysisItemId: '13', row: 1, column: 0, width: 2, height: 1, name: null, subType: null },
  ],
}

const GRAPH = {
  collection: 'defects',
  x: { name: 'status', label: 'Status' },
  groupBy: null,
  filters: [],
  buckets: [{ value: 'Open', label: 'Open', size: 3, expression: '', drill: 'Open', children: [] }],
}

function serve(tree: unknown) {
  const calls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      calls.push(url)
      if (url.startsWith('/api/analysis/dashboards/tree')) return { ok: true, status: 200, json: async () => tree }
      if (url.startsWith('/api/analysis/dashboards/pages/')) return { ok: true, status: 200, json: async () => DETAIL }
      if (url.startsWith('/api/analysis/items/11/graph')) {
        return {
          ok: false,
          status: 422,
          json: async () => ({ error: 'unsupported', detail: 'Only summary graphs are drawn so far; this one is an age graph.' }),
        }
      }
      return { ok: true, status: 200, json: async () => GRAPH }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('DashboardPanel', () => {
  it('lists pages under Public and Private; ALM’s own folders stay out of sight when they hold no page', async () => {
    serve({ folders: [PUBLIC, PRIVATE, MENU], pages: [page('1001', 'Health'), page('1002', 'Mine', '1002')] })
    render(<DashboardPanel project="D/P" />)
    expect(await screen.findByRole('button', { name: /Health/ })).toBeTruthy()
    expect(screen.getByRole('button', { name: /Mine/ })).toBeTruthy()
    expect(screen.queryByRole('button', { name: /Built-in folders/ })).toBeNull()
    expect(screen.getByText('Choose a page to see its graphs.')).toBeTruthy()
  })

  it('lays a page out on ALM’s grid: each cell drawn, or saying why not', async () => {
    const calls = serve({ folders: [PUBLIC], pages: [page('1001', 'Health')] })
    render(<DashboardPanel project="D/P" />)

    // The only page opens by itself.
    expect(await screen.findByRole('heading', { name: 'Project health' })).toBeTruthy()
    expect(calls).toContain('/api/analysis/dashboards/pages/1001?project=D%2FP')
    expect(screen.getByText('Where things stand.')).toBeTruthy()

    const grid = document.querySelector('.dashboard-grid') as HTMLElement
    expect(grid.style.getPropertyValue('--grid-columns')).toBe('2')
    const cells = Array.from(document.querySelectorAll<HTMLElement>('.dashboard-cell'))
    expect(cells.map((c) => c.style.getPropertyValue('--cell-column'))).toEqual(['1 / span 1', '2 / span 1', '1 / span 2'])
    expect(cells.map((c) => c.style.getPropertyValue('--cell-row'))).toEqual(['1 / span 1', '1 / span 1', '2 / span 1'])

    expect((await screen.findByRole('img')).getAttribute('aria-label')).toBe('defects by Status: Open 3')
    expect(await screen.findByText(/this one is an age graph/)).toBeTruthy()
    expect(screen.getByText(/could not read — deleted, or private to someone else/)).toBeTruthy()
    // The unreadable cell asks nothing of the server.
    expect(calls.some((c) => c.includes('/items/13/'))).toBe(false)
  })

  it('an empty project says so', async () => {
    serve({ folders: [PUBLIC], pages: [] })
    render(<DashboardPanel project="D/P" />)
    expect(await screen.findByText('This project has no dashboard pages.')).toBeTruthy()
  })

  it('a page in one of ALM’s own folders is reachable under Built-in folders', async () => {
    serve({ folders: [PUBLIC, MENU], pages: [page('1003', 'Menu page', '1015'), page('1001', 'Health')] })
    render(<DashboardPanel project="D/P" />)
    await userEvent.click(await screen.findByRole('button', { name: /Built-in folders/ }))
    await userEvent.click(screen.getByRole('button', { name: /Defects menu/ }))
    expect(screen.getByRole('button', { name: /Menu page/ })).toBeTruthy()
  })
})
