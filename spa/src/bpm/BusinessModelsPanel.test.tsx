import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { BusinessModelsPanel } from './BusinessModelsPanel.tsx'

/** Business Models (probe 67) - invented names. */

const MODEL = {
  id: '3', name: 'Order to cash', parentId: '2', notation: 'BPMN', notationVersion: '1.0', author: 'qa', status: null,
  priority: null, activities: 1, paths: 1, subModel: false, sourceFile: null, importDate: null, vendor: null,
}

const TREE = { folders: [{ id: '2', name: 'Processes', parentId: '0' }], models: [MODEL, { ...MODEL, id: '4', name: 'Returns' }] }

function element(over: Record<string, unknown>) {
  return {
    id: null, guid: null, name: null, type: null, subtype: null, x: null, y: null, width: null, height: null,
    points: [], source: null, target: null, pool: null, lane: null, embeddedIn: null, visible: null, testable: null,
    status: null, requirementId: null, ...over,
  }
}

const DETAIL = {
  model: MODEL,
  elements: [
    element({ id: '10', guid: 'a', name: 'Take order', type: 'bpmn_activity_task', x: 10, y: 10, width: 90, height: 40, testable: 'Y' }),
    element({ id: '11', guid: 'b', name: 'Done', type: 'bpmn_event_end_plain', x: 150, y: 15, width: 30, height: 30 }),
    element({ id: '12', type: 'bpmn_connector_sequenceflow', source: 'a', target: 'b' }),
  ],
  paths: [{ id: '5', name: 'Happy path', activities: 1, status: null, priority: null, requirementId: '77' }],
}

function serve(tree: { status: number; body: unknown } = { status: 200, body: TREE }) {
  const calls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      calls.push(url)
      if (url.startsWith('/api/business-models/tree')) {
        return { ok: tree.status === 200, status: tree.status, json: async () => tree.body }
      }
      return { ok: true, status: 200, json: async () => DETAIL }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('BusinessModelsPanel', () => {
  it('lists models under their folders, and draws a chosen one with its paths', async () => {
    const calls = serve()
    render(<BusinessModelsPanel project="D/P" />)
    await userEvent.click(await screen.findByRole('button', { name: /Order to cash/ }))

    expect(await screen.findByRole('heading', { name: 'Order to cash' })).toBeTruthy()
    expect(calls).toContain('/api/business-models/3?project=D%2FP')
    expect(screen.getByRole('img').getAttribute('aria-label')).toContain('2 shapes and 1 connectors')
    expect(document.querySelectorAll('.bpm-node')).toHaveLength(2)
    expect(document.querySelectorAll('.bpm-edge')).toHaveLength(1)
    expect(screen.getByRole('row', { name: /Happy path/ }).textContent).toContain('77')
  })

  it('picking a shape shows what ALM knows about it', async () => {
    serve()
    render(<BusinessModelsPanel project="D/P" />)
    await userEvent.click(await screen.findByRole('button', { name: /Order to cash/ }))
    await userEvent.click(await screen.findByRole('button', { name: 'Take order (bpmn_activity_task)' }))
    expect(document.querySelector('.bpm-picked')?.textContent).toContain('TestableY')
    expect(document.querySelector('.bpm-node.is-selected')).toBeTruthy()
  })

  it('a server without the OTA sidecar says so, in the server’s words', async () => {
    serve({
      status: 503,
      body: { error: 'needs-ota-sidecar', detail: 'this server does not run the OTA sidecar.' },
    })
    render(<BusinessModelsPanel project="D/P" />)
    expect(await screen.findByText(/does not run the OTA sidecar/)).toBeTruthy()
  })
})
