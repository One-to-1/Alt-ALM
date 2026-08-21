import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { RelatedTab, RelatedTable } from '../api/client.ts'
import { LinkPicker } from './LinkPicker.tsx'

/**
 * The link picker, driven the way a user drives it.
 *
 * <h2>What is at stake</h2>
 *
 * Two things a reading of the component would not catch:
 *
 * <ol>
 *   <li>The request must name a <strong>tab and a table</strong>, never a link collection. The
 *       server rebuilds the write shape from relation metadata, which is what keeps
 *       {@code requirement-id}/{@code test-id} out of this codebase. A URL carrying the collection
 *       would still work today and would be wrong on the first project that stores coverage
 *       differently.
 *   <li>An <strong>unknown</strong> outcome must leave no way to press Link again. ALM refuses a
 *       duplicate with an HTTP 500 (probe 38), our rule maps a 5xx to unknown, and a live button
 *       under that banner invites a second write of something that may already have landed.
 * </ol>
 */

const TABLE: RelatedTable = {
  key: 'tbl',
  label: 'Test Coverage',
  targetEntity: 'test',
  targetCollection: 'tests',
  scopeField: 'requirement-id',
  scopeFixed: { 'entity-type': 'test' },
  navigable: true,
  // The shape the server derived. This component never reads its fields — it is here because
  // `link` being non-null is what made the picker openable in the first place.
  link: {
    collection: 'requirement-coverages',
    ownerField: 'requirement-id',
    targetField: 'test-id',
    fixed: { 'entity-type': 'test' },
  },
}

const TAB: RelatedTab = {
  key: 'cov',
  label: 'Test Coverage',
  collection: 'requirement-coverages',
  attachment: false,
  relations: ['requirementToTestConnection'],
  tables: [TABLE],
}

const GRID = {
  collection: 'tests',
  writable: true,
  columns: [{ name: 'name', label: 'Name', type: 'STRING', listId: 0, multiValue: false }],
  rows: [
    { id: '21', values: { name: ['Login smoke test'] } },
    { id: '22', values: { name: ['Logout test'] } },
  ],
  page: { rowsReturned: 2, reportedTotal: 2, mayHaveMore: false },
}

/** Routes by URL: the search hits the grid endpoint, the link hits the records endpoint. */
function server(writeBody: unknown) {
  const fetchMock = vi.fn().mockImplementation((url: string) => {
    const body = url.includes('/api/records/') ? writeBody : GRID
    return Promise.resolve({ ok: true, status: 200, json: async () => body })
  })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function renderPicker(linkedIds: string[] = [], onLinked = () => {}) {
  render(
    <LinkPicker
      project="PROJ"
      collection="requirements"
      entityId="7001"
      tab={TAB}
      table={TABLE}
      linkedIds={new Set(linkedIds)}
      onLinked={onLinked}
      onClose={() => {}}
    />,
  )
}

function button(name: string): HTMLButtonElement {
  return screen.getByRole('button', { name }) as HTMLButtonElement
}

/** Every Link button on screen. Typed, because `HTMLElement` has no `disabled`. */
function linkButtons(): HTMLButtonElement[] {
  return screen.getAllByRole('button', { name: 'Link' }) as HTMLButtonElement[]
}

async function searchFor(term: string) {
  await userEvent.type(screen.getByLabelText('Search tests by name'), term)
  await userEvent.click(button('Search'))
  await waitFor(() => expect(screen.getByText('Login smoke test')).toBeTruthy())
}

afterEach(() => {
  // No setup file in this suite, so a render survives into the next test and turns a
  // single-element query into "found multiple elements".
  cleanup()
  vi.unstubAllGlobals()
})

describe('finding a record', () => {
  it('lists candidates from the TARGET collection, not the link collection', async () => {
    const fetchMock = server({ outcome: 'COMMITTED', id: '3', retried: false })
    renderPicker()

    await searchFor('login')

    // `tests` is what a user picks from; `requirement-coverages` is where the row lands. Searching
    // the link collection would list existing coverage rows — plausible-looking and useless.
    const searched = fetchMock.mock.calls.map((c) => String(c[0])).find((u) => u.includes('/grid'))
    expect(searched).toContain('tests')
    expect(searched).not.toContain('requirement-coverages')
  })

  it('shows an already-linked record as linked, with no button to press', async () => {
    server({ outcome: 'COMMITTED', id: '3', retried: false })
    renderPicker(['21'])

    await searchFor('test')

    // ⚠️ ALM answers a duplicate link with HTTP 500 (probe 38). That becomes `unknown`, verification
    // finds the row that was already there, and the user is told the write "appears to have taken
    // effect" — true of the link, false of this write. Not offering the action avoids the claim.
    expect(screen.getByText('Already linked')).toBeTruthy()
    expect(screen.getAllByRole('button', { name: 'Link' })).toHaveLength(1)
  })
})

describe('creating the link', () => {
  it('posts to the tab and table, carrying only the target id', async () => {
    const fetchMock = server({ outcome: 'COMMITTED', id: '3', retried: false })
    renderPicker()
    await searchFor('login')

    await userEvent.click(screen.getAllByRole('button', { name: 'Link' })[0])

    const write = fetchMock.mock.calls.find((c) => String(c[0]).includes('/links/'))
    if (!write) throw new Error('no link request was made')
    expect(String(write[0])).toContain('/api/records/requirements/7001/links/cov/tbl')
    // The body names no fields. Which columns a link is made of is the server's answer, from the
    // same metadata that drew this tab.
    expect(JSON.parse(String((write[1] as { body: string }).body))).toEqual({ targetId: '21' })
  })

  it('tells the tab to re-read once the link commits', async () => {
    const onLinked = vi.fn()
    server({ outcome: 'COMMITTED', id: '3', retried: false })
    renderPicker([], onLinked)
    await searchFor('login')

    await userEvent.click(screen.getAllByRole('button', { name: 'Link' })[0])

    await waitFor(() => expect(onLinked).toHaveBeenCalledTimes(1))
  })

  it('stays usable after a committed link — linking several records is the normal case', async () => {
    server({ outcome: 'COMMITTED', id: '3', retried: false })
    renderPicker()
    await searchFor('login')

    await userEvent.click(screen.getAllByRole('button', { name: 'Link' })[0])

    // Linking several records in a row is the normal case; a picker that closed itself after each
    // success would make the common path the awkward one.
    await waitFor(() => expect(linkButtons()[0].disabled).toBe(false))
  })
})

describe('⚠️ a VERIFIED unknown — which on this deployment is the NORMAL coverage outcome', () => {
  const VERIFIED_UNKNOWN = {
    outcome: 'UNKNOWN',
    id: '3',
    verified: true,
    retried: false,
    errorId: 'qccore.general-error',
    detail: 'ALM returned a server error, but a follow-up query found the record.',
    problems: [],
  }

  it('still tells the tab to re-read', async () => {
    const onLinked = vi.fn()
    server(VERIFIED_UNKNOWN)
    renderPicker([], onLinked)
    await searchFor('login')

    await userEvent.click(linkButtons()[0])

    // ⚠️ Probe 39: a coverage create on this project answers HTTP 500 and commits, every time. If
    // only `committed` refreshed the tab, the link would be in ALM, missing from the list on
    // screen, and offered again — which ALM would then refuse with another 500.
    await waitFor(() => expect(onLinked).toHaveBeenCalledTimes(1))
  })

  it('leaves the other candidates linkable', async () => {
    server(VERIFIED_UNKNOWN)
    renderPicker()
    await searchFor('login')

    await userEvent.click(linkButtons()[0])

    // Every button here is a DIFFERENT write to a different record, so an unresolved-looking
    // outcome for one says nothing about the next. Locking the whole picker on the outcome ALM
    // gives for every successful coverage link would make it single-use.
    await waitFor(() => expect(screen.getByRole('status')).toBeTruthy())
    expect(linkButtons().every((b) => !b.disabled)).toBe(true)
  })
})

describe('⚠️ an UNRESOLVED unknown outcome', () => {
  it('leaves no live Link button anywhere in the picker', async () => {
    server({
      outcome: 'UNKNOWN',
      id: null,
      verified: false,
      retried: false,
      errorId: 'qccore.general-error',
      detail: 'ALM returned a server error.',
      problems: [],
    })
    renderPicker()
    await searchFor('login')

    await userEvent.click(screen.getAllByRole('button', { name: 'Link' })[0])

    // The banner alone is not enough: the record editor shipped with exactly this bug — correct
    // banner, live Save button underneath — and its first component-test run is what found it.
    await waitFor(() =>
      expect(linkButtons().every((b) => b.disabled)).toBe(true),
    )
  })

  it('does not offer Retry, whatever the wording says', async () => {
    server({
      outcome: 'UNKNOWN',
      id: null,
      verified: false,
      retried: false,
      errorId: 'qccore.general-error',
      detail: 'ALM returned a server error.',
      problems: [],
    })
    renderPicker()
    await searchFor('login')

    await userEvent.click(screen.getAllByRole('button', { name: 'Link' })[0])

    // An absence, asserted directly, because an absence is not something a reviewer notices.
    await waitFor(() => expect(screen.getByRole('status')).toBeTruthy())
    expect(screen.queryByRole('button', { name: /retry/i })).toBeNull()
  })
})
