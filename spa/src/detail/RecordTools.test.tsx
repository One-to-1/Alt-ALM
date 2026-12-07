import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { RecordTools } from './RecordTools.tsx'

/** The tools live in the More menu: open it, then pick. */
async function pick(name: string) {
  await userEvent.click(screen.getByRole('button', { name: 'More actions' }))
  await userEvent.click(screen.getByRole('menuitem', { name }))
}

/** Copy link + Duplicate (user, 2026-12-04) - invented records. */

function stubDuplicate(status: number, body: unknown) {
  const fetchMock = vi.fn(async (_url: string) => ({ ok: status < 400, status, json: async () => body }))
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

const record = (outcome: string, id: string | null) => ({
  outcome,
  id,
  verified: false,
  retried: false,
  errorId: outcome === 'REJECTED' ? 'qccore.x' : null,
  detail: outcome === 'REJECTED' ? 'Duplicate name' : 'ok',
  problems: [],
})

const counts = { parametersCopied: 0, parametersFailed: 0, stepsCopied: 0, stepsFailed: 0 }

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('RecordTools', () => {
  it('Copy link writes a link that opens THIS record in its own collection', async () => {
    const writeText = vi.fn(async (_text: string) => {})
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } })
    render(<RecordTools project="D/P" collection="tests" id="52" writable={false} />)
    await pick('Copy link')
    const link = new URL(writeText.mock.calls[0][0])
    expect(Object.fromEntries(link.searchParams)).toEqual({ project: 'D/P', module: 'tests', view: 'grid', id: '52' })
    expect(await screen.findByText('Link copied.')).toBeTruthy()
  })

  it('a folder offers neither: a link would reopen it as a record of the module', () => {
    render(<RecordTools project="D/P" collection="test-set-folders" id="18" writable onDuplicated={() => {}} />)
    // Nothing to offer, so no More button at all.
    expect(screen.queryByRole('button', { name: 'More actions' })).toBeNull()
  })

  it('Delete is last, after a rule, and opens the host confirmation; Esc closes the menu onto its button', async () => {
    const onDelete = vi.fn()
    render(<RecordTools project="D/P" collection="defects" id="3" writable onDuplicated={() => {}} onDelete={onDelete} />)
    const more = screen.getByRole('button', { name: 'More actions' })
    await userEvent.click(more)
    const items = screen.getAllByRole('menuitem').map((i) => i.textContent)
    expect(items).toEqual(['Copy link', 'Duplicate', 'Delete…'])
    expect(screen.getByRole('separator')).toBeTruthy()
    expect(document.activeElement?.textContent).toBe('Copy link')
    await userEvent.keyboard('{ArrowUp}')
    expect(document.activeElement?.textContent).toBe('Delete…')
    await userEvent.keyboard('{Escape}')
    expect(screen.queryByRole('menu')).toBeNull()
    expect(document.activeElement).toBe(more)
    await pick('Delete…')
    expect(onDelete).toHaveBeenCalled()
  })

  it('Duplicate reports what was copied and hands the copy to the host', async () => {
    const fetchMock = stubDuplicate(201, {
      record: record('COMMITTED', '64'), name: 'T (copy 2)', ...counts, parametersCopied: 3, stepsCopied: 3,
    })
    const onDuplicated = vi.fn()
    render(<RecordTools project="D/P" collection="tests" id="52" writable onDuplicated={onDuplicated} />)
    await pick('Duplicate')
    expect(await screen.findByText('Created “T (copy 2)” with 3 parameters and 3 design steps.')).toBeTruthy()
    expect(onDuplicated).toHaveBeenCalledWith('64')
    expect(String(fetchMock.mock.calls[0][0])).toContain('/api/records/tests/52/duplicate?project=D%2FP')
  })

  it('an unknown outcome (502) says a copy may exist and reloads, rather than inviting a second copy', async () => {
    stubDuplicate(502, { record: record('UNKNOWN', null), name: 'D (copy)', ...counts })
    const onDuplicated = vi.fn()
    render(<RecordTools project="D/P" collection="defects" id="3" writable onDuplicated={onDuplicated} />)
    await pick('Duplicate')
    expect(await screen.findByText(/may or may not have been created/)).toBeTruthy()
    expect(onDuplicated).toHaveBeenCalledWith(null)
  })

  it('a refusal shows the reason and selects nothing', async () => {
    stubDuplicate(400, { record: record('REJECTED', null), name: 'R (copy)', ...counts })
    const onDuplicated = vi.fn()
    render(<RecordTools project="D/P" collection="requirements" id="9" writable onDuplicated={onDuplicated} />)
    await pick('Duplicate')
    expect(await screen.findByText(/ALM refused the copy: Duplicate name/)).toBeTruthy()
    expect(onDuplicated).not.toHaveBeenCalled()
  })
})
