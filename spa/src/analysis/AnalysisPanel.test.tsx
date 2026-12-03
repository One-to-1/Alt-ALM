import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { AnalysisPanel } from './AnalysisPanel.tsx'

/** ALM's Analysis View over REST (probe 61). */

const TREE = {
  folders: [
    { id: '1', name: 'Public', parentId: '-1', isPublic: true, owner: null, logicalName: 'hp.analysis.public' },
    { id: '2', name: 'Private', parentId: '-1', isPublic: false, owner: null, logicalName: 'hp.analysis.private' },
    { id: '5', name: 'Quality', parentId: '1', isPublic: true, owner: 'qa', logicalName: null },
    {
      id: '9', name: 'Defects Analysis Menu', parentId: '-1', isPublic: true, owner: null,
      logicalName: 'hp.qc.defect-main-analysis-menu',
    },
  ],
  items: [
    {
      id: '1001', name: 'Defects by status', parentId: '5', type: 'Graph', subType: 'SummaryGraph', module: 'defect',
      isPublic: true, owner: 'qa', lastModified: '2026-11-30 10:00:00',
    },
    {
      id: '1002', name: 'Release report', parentId: '1', type: 'TemplateReport', subType: 'TemplateBasedReport',
      module: 'UnspecifiedEntity', isPublic: true, owner: 'qa', lastModified: null,
    },
  ],
}

const DETAIL = {
  item: TREE.items[0],
  description: '<html><body><p>Open work, by status.</p></body></html>',
  graph: { xAxisField: 'BG_STATUS', groupByField: 'BG_SEVERITY', sumOfField: null, filtered: true },
}

const GRAPH = {
  collection: 'defects',
  x: { name: 'status', label: 'Status' },
  groupBy: null,
  filters: [],
  buckets: [
    { value: 'Open', label: 'Open', size: 3, expression: '', drill: 'Open', children: [] },
    { value: 'Closed', label: 'Closed', size: 1, expression: '', drill: 'Closed', children: [] },
  ],
}

function serve(graph: { status: number; body: unknown } = { status: 200, body: GRAPH }) {
  const calls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      calls.push(url)
      if (url.includes('/graph')) return { ok: graph.status === 200, status: graph.status, json: async () => graph.body }
      const body = url.startsWith('/api/analysis/tree') ? TREE : DETAIL
      return { ok: true, status: 200, json: async () => body }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('AnalysisPanel', () => {
  it('shows ALM’s folders with the top level open, and nested folders closed until asked', async () => {
    const calls = serve()
    render(<AnalysisPanel project="D/P" />)
    expect(await screen.findByRole('button', { name: /Public/ })).toBeTruthy()
    expect(screen.getByRole('button', { name: /Private/ })).toBeTruthy()
    expect(screen.getByRole('button', { name: /Release report/ })).toBeTruthy()
    expect(screen.queryByRole('button', { name: /Defects by status/ })).toBeNull()
    expect(calls).toEqual(['/api/analysis/tree?project=D%2FP'])

    await userEvent.click(screen.getByRole('button', { name: /Quality/ }))
    expect(screen.getByRole('button', { name: /Defects by status/ })).toBeTruthy()
  })

  it('ALM’s own system folders sit under one folded entry, not beside Public and Private', async () => {
    serve()
    render(<AnalysisPanel project="D/P" />)
    await screen.findByRole('button', { name: /Public/ })
    expect(screen.queryByRole('button', { name: /Defects Analysis Menu/ })).toBeNull()
    await userEvent.click(screen.getByRole('button', { name: /Built-in menus and reports/ }))
    expect(screen.getByRole('button', { name: /Defects Analysis Menu/ })).toBeTruthy()
  })

  it('a chosen graph shows its kind, its axes, its description as text, and why it cannot be drawn', async () => {
    const calls = serve({
      status: 422,
      body: { error: 'unsupported', detail: 'This graph has a filter Alt-ALM cannot read yet.' },
    })
    render(<AnalysisPanel project="D/P" />)
    await userEvent.click(await screen.findByRole('button', { name: /Quality/ }))
    await userEvent.click(screen.getByRole('button', { name: /Defects by status/ }))

    expect(await screen.findByRole('heading', { name: 'Defects by status' })).toBeTruthy()
    expect(calls).toContain('/api/analysis/items/1001?project=D%2FP')
    expect(screen.getByText('Summary graph', { selector: 'dd' })).toBeTruthy()
    expect(screen.getByText('BG_STATUS')).toBeTruthy()
    expect(screen.getByText('BG_SEVERITY')).toBeTruthy()
    expect(screen.getByText(/Open work, by status\./)).toBeTruthy()
    expect(screen.getByText(/does not read yet/)).toBeTruthy()
    expect((await screen.findByText(/has a filter Alt-ALM cannot read yet/)).textContent).toBeTruthy()
    // Memo HTML never reaches the DOM as markup.
    expect(document.querySelector('.analysis-description p')).toBeNull()
  })

  it('a drawable graph is drawn from the server\u2019s counts', async () => {
    const calls = serve()
    render(<AnalysisPanel project="D/P" />)
    await userEvent.click(await screen.findByRole('button', { name: /Quality/ }))
    await userEvent.click(screen.getByRole('button', { name: /Defects by status/ }))
    const chart = await screen.findByRole('img')
    expect(chart.getAttribute('aria-label')).toBe('defects by Status: Open 3, Closed 1')
    expect(calls).toContain('/api/analysis/items/1001/graph?project=D%2FP')
  })
})
