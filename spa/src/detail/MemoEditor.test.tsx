import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { MemoEditor } from './MemoEditor.tsx'

/** The memo editor, driven the way a user drives it (P5). */

const RAW = '<html><body><p>The system shall log in.</p></body></html>'

function props(overrides: Partial<Parameters<typeof MemoEditor>[0]> = {}) {
  return {
    project: 'D/P',
    collection: 'requirements',
    recordId: '7',
    field: 'description',
    label: 'Description',
    raw: RAW,
    onReload: vi.fn(),
    onClose: vi.fn(),
    ...overrides,
  }
}

function respondWith(status: number, body: unknown) {
  const fetchMock = vi.fn().mockResolvedValue({ ok: status >= 200 && status < 300, status, json: async () => body })
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

function body(): HTMLElement {
  return screen.getByRole('textbox', { name: 'Description' })
}

function edit(html: string) {
  body().innerHTML = html
  fireEvent.input(body())
}

function button(name: string | RegExp): HTMLButtonElement {
  return screen.getByRole('button', { name }) as HTMLButtonElement
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('MemoEditor', () => {
  it('opens on the memo as formatted text, with nothing to save until something changes', () => {
    render(<MemoEditor {...props()} />)
    expect(body().innerHTML).toContain('The system shall log in.')
    expect(button('No changes').disabled).toBe(true)
  })

  it('saves the whole document, with the memo as read as its baseline', async () => {
    const fetchMock = respondWith(200, { outcome: 'COMMITTED', id: '7', retried: false })
    const p = props()
    render(<MemoEditor {...p} />)
    edit('<p>The system shall log in <b>twice</b>.</p>')
    fireEvent.click(button('Save description'))

    await waitFor(() => expect(p.onClose).toHaveBeenCalled())
    const init = fetchMock.mock.calls[0][1]
    const sent = JSON.parse(init.body)
    expect(init.method).toBe('PUT')
    expect(sent.fields.description).toBe('<html><body><p>The system shall log in <b>twice</b>.</p></body></html>')
    expect(sent.expectedValues.description).toBe(RAW)
    expect(p.onReload).toHaveBeenCalled()
  })

  it('an unknown outcome offers only a reload - no second save', async () => {
    respondWith(502, { outcome: 'UNKNOWN', id: null, verified: false, retried: false, errorId: '', detail: '500' })
    render(<MemoEditor {...props()} />)
    edit('<p>changed</p>')
    fireEvent.click(button('Save description'))

    await waitFor(() => expect(screen.getByRole('status')).toBeTruthy())
    expect(screen.queryByRole('button', { name: /^Save/ })).toBeNull()
    expect(screen.queryByRole('button', { name: 'Try again' })).toBeNull()
    expect(button('Reload the record')).toBeTruthy()
  })

  it('a paste lands sanitised', () => {
    render(<MemoEditor {...props()} />)
    const exec = vi.fn()
    document.execCommand = exec
    fireEvent.paste(body(), {
      clipboardData: { getData: (t: string) => (t === 'text/html' ? '<b>x</b><script>bad()</script>' : 'x') },
    })
    expect(exec).toHaveBeenCalledWith('insertHTML', false, '<b>x</b>')
  })
})
