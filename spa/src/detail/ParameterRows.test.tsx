import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { RelatedTab } from '../api/client.ts'
import { RelatedRows } from './RelatedRows.tsx'

/**
 * A test's Parameters tab (P2 #45). Probe 41 is why these cases exist: ALM refuses a duplicate name
 * case-insensitively with a 500 that stores nothing, and it lets a parameter a step still uses be
 * deleted with a 200 — quietly turning that step's <<<token>>> into plain text.
 */

const TAB: RelatedTab = {
  key: 'test-parameter',
  label: 'Test Parameters',
  collection: 'test-parameters',
  attachment: false,
  relations: ['testToParameterComposition'],
  tables: [
    {
      key: 'test-parameter',
      label: 'Test Parameters',
      targetEntity: 'test-parameter',
      targetCollection: '',
      scopeField: 'parent-id',
      scopeFixed: {},
      navigable: false,
      link: null,
    },
  ],
}

const col = (name: string, label: string, type = 'STRING') => ({
  name, label, type, listId: 0, multiValue: false,
})

const ROWS = [
  {
    tabKey: 'test-parameter',
    tableKey: 'test-parameter',
    label: 'Test Parameters',
    targets: {},
    grid: {
      collection: 'test-parameters',
      writable: false,
      columns: [
        col('name', 'Parameter Name'),
        col('default-value', 'Default Value', 'MEMO'),
        col('description', 'Description', 'MEMO'),
        col('ref-count', 'Ref Count', 'NUMBER'),
      ],
      rows: [
        { id: '11', values: { name: ['browser'], 'default-value': ['firefox'], 'ref-count': ['1'] } },
        { id: '12', values: { name: ['user'], 'default-value': [], 'ref-count': ['0'] } },
      ],
      page: { rowsReturned: 2, reportedTotal: 2, mayHaveMore: false },
    },
  },
]

/** fetch that answers the tab read with ROWS and each write with the next queued response. */
function stubWrites(...writes: Array<{ status: number; body: unknown }>) {
  const calls: Array<{ url: string; init?: RequestInit }> = []
  const queue = [...writes]
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init })
      if (init?.method && init.method !== 'GET') {
        const next = queue.shift() ?? { status: 500, body: {} }
        return { ok: next.status < 400, status: next.status, json: async () => next.body }
      }
      // A real tick, as a network read takes — see RelatedRows.test.tsx for the bug this exposed.
      await new Promise((resolve) => setTimeout(resolve, 20))
      return { ok: true, status: 200, json: async () => ROWS }
    }),
  )
  return calls
}

const reads = (calls: Array<{ init?: RequestInit }>) =>
  calls.filter((c) => !c.init?.method || c.init.method === 'GET')

function renderTab({ writable = true, collection = 'tests' } = {}) {
  render(
    <RelatedRows
      project="PROJ"
      collection={collection}
      entityId="22"
      tab={TAB}
      onNavigate={() => {}}
      writable={writable}
    />,
  )
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('the Parameters tab', () => {
  it('lists the parameters with their default value and use count', async () => {
    stubWrites()
    renderTab()
    expect(await screen.findByText('browser')).toBeTruthy()
    expect(screen.getByText('firefox')).toBeTruthy()
    expect(screen.getByRole('columnheader', { name: 'Ref Count' })).toBeTruthy()
    // Counted as what they are, not as "records".
    expect(document.querySelector('.related-count')?.textContent).toBe('2 parameters')
  })

  it('adds a parameter as plain text through the test-owned route, then re-reads', async () => {
    const calls = stubWrites({
      status: 201,
      body: { outcome: 'COMMITTED', id: '13', verified: false, retried: false, errorId: '', detail: 'committed', problems: [] },
    })
    renderTab()
    await userEvent.click(await screen.findByRole('button', { name: 'Add parameter…' }))
    await userEvent.type(screen.getByLabelText('Name'), 'env')
    await userEvent.type(screen.getByLabelText('Default value'), 'a<b')
    await userEvent.click(screen.getByRole('button', { name: 'Add parameter' }))

    await waitFor(() => expect(reads(calls)).toHaveLength(2))
    const post = calls.find((c) => c.init?.method === 'POST')!
    expect(post.url).toContain('/api/records/tests/22/parameters')
    // Plain text on the wire: escaping for ALM's memo field is the BFF's job, done once.
    expect(JSON.parse(post.init!.body as string)).toEqual({ name: 'env', defaultValue: 'a<b' })
    // The form closes on success.
    expect(screen.queryByRole('form', { name: 'New parameter' })).toBeNull()
  })

  it('⚠️ refuses a name that differs only in case, before any request', async () => {
    const calls = stubWrites()
    renderTab()
    await userEvent.click(await screen.findByRole('button', { name: 'Add parameter…' }))
    await userEvent.type(screen.getByLabelText('Name'), 'BROWSER')

    expect(screen.getByText(/already has a parameter named “browser”/)).toBeTruthy()
    expect((screen.getByRole('button', { name: 'Add parameter' }) as HTMLButtonElement).disabled).toBe(true)
    expect(calls.some((c) => c.init?.method === 'POST')).toBe(false)
  })

  it("shows ALM's refusal when a duplicate slips past (a concurrent add) and keeps the form", async () => {
    stubWrites({
      status: 400,
      body: { outcome: 'REJECTED', id: null, verified: false, retried: false, errorId: 'qccore.general-error', detail: "Duplicate Test Parameter: 'env'", problems: [] },
    })
    renderTab()
    await userEvent.click(await screen.findByRole('button', { name: 'Add parameter…' }))
    await userEvent.type(screen.getByLabelText('Name'), 'env')
    await userEvent.click(screen.getByRole('button', { name: 'Add parameter' }))

    expect((await screen.findByRole('alert')).textContent).toMatch(/Duplicate Test Parameter/)
    expect(screen.getByRole('form', { name: 'New parameter' })).toBeTruthy()
  })

  it('⚠️ an unknown add warns, closes nothing to resubmit, and offers no retry', async () => {
    stubWrites({
      status: 502,
      body: { outcome: 'UNKNOWN', id: null, verified: false, retried: false, errorId: '', detail: 'the create may still have taken effect', problems: [] },
    })
    renderTab()
    await userEvent.click(await screen.findByRole('button', { name: 'Add parameter…' }))
    await userEvent.type(screen.getByLabelText('Name'), 'env')
    await userEvent.click(screen.getByRole('button', { name: 'Add parameter' }))

    expect((await screen.findByRole('alert')).textContent).toMatch(/may still have taken effect/)
    expect(screen.queryByRole('button', { name: /retry|try again/i })).toBeNull()
  })

  it('⚠️ removing a parameter a step uses says so on the confirm, then deletes the row by id', async () => {
    const calls = stubWrites({
      status: 200,
      body: { outcome: 'COMMITTED', id: '11', verified: false, retried: false, errorId: '', detail: 'committed', problems: [] },
    })
    renderTab()
    await userEvent.click(await screen.findByRole('button', { name: 'Remove parameter browser' }))
    const confirm = screen.getByRole('button', {
      name: 'Confirm removing parameter browser, which a step uses',
    })
    expect(confirm.textContent).toMatch(/Used in steps/)
    await userEvent.click(confirm)

    await waitFor(() => expect(calls.some((c) => c.init?.method === 'DELETE')).toBe(true))
    expect(calls.find((c) => c.init?.method === 'DELETE')!.url).toContain(
      '/api/records/test-parameters/11',
    )
  })

  it('an unused parameter gets the plain confirm', async () => {
    stubWrites()
    renderTab()
    await userEvent.click(await screen.findByRole('button', { name: 'Remove parameter user' }))
    expect(screen.getByRole('button', { name: 'Confirm removing parameter user' }).textContent).toBe(
      'Remove?',
    )
  })

  it('offers neither add nor remove on a project that is not writable', async () => {
    stubWrites()
    renderTab({ writable: false })
    await screen.findByText('browser')
    expect(screen.queryByRole('button', { name: /add parameter/i })).toBeNull()
    expect(screen.queryByRole('button', { name: /^remove/i })).toBeNull()
  })
})
