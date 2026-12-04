import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { useEffect } from 'react'
import { useSidePane } from './useSidePane.ts'
import { PaneToggle } from './PaneToggle.tsx'

/**
 * The menu / preview side panes (user, 2026-12-04): an icon sliver that expands over the main pane, docked when
 * pinned and there is room. A hover PEEK closes on leave; a deliberate open STAYS until dismissed.
 */

function Harness({ fits = true, openOnMount = false }) {
  const pane = useSidePane('testPinned', fits, true, '.keep tr')
  const { show } = pane
  useEffect(() => {
    if (openOnMount) show()
  }, [openOnMount, show])
  return (
    <div>
      <PaneToggle pane={pane} name="Menu" icon={null} />
      <div
        ref={pane.paneRef}
        data-testid="pane"
        data-docked={pane.docked}
        data-expanded={pane.expanded}
        onPointerEnter={pane.onPointerEnter}
        onPointerLeave={pane.onPointerLeave}
        onFocus={pane.onFocus}
      >
        <button type="button">section</button>
        <input aria-label="field" />
      </div>
      <table className="keep">
        <tbody>
          <tr>
            <td>a record row</td>
          </tr>
        </tbody>
      </table>
      <p>outside</p>
    </div>
  )
}

const pane = () => screen.getByTestId('pane')
const toggle = () => screen.getByRole('button', { name: /Menu/ })
const expanded = () => pane().dataset.expanded

beforeEach(() => localStorage.clear())
afterEach(() => {
  cleanup()
  vi.useRealTimers()
})

describe('useSidePane', () => {
  it('starts as a sliver; the toggle opens it and closes it', () => {
    render(<Harness />)
    expect(expanded()).toBe('false')
    fireEvent.click(toggle())
    expect(expanded()).toBe('true')
    expect(toggle().getAttribute('aria-expanded')).toBe('true')
    fireEvent.click(toggle())
    expect(expanded()).toBe('false')
  })

  it('opened on purpose, it STAYS open wherever the pointer goes', () => {
    vi.useFakeTimers()
    render(<Harness openOnMount />)
    expect(expanded()).toBe('true')
    fireEvent.pointerEnter(pane())
    fireEvent.pointerLeave(pane())
    act(() => vi.advanceTimersByTime(2000))
    expect(expanded()).toBe('true')
  })

  it('a hover peek opens after a rest and closes when the pointer leaves', () => {
    vi.useFakeTimers()
    render(<Harness />)
    fireEvent.pointerEnter(pane())
    fireEvent.pointerLeave(pane()) // crossing it on the way past
    act(() => vi.advanceTimersByTime(500))
    expect(expanded()).toBe('false')
    fireEvent.pointerEnter(pane())
    act(() => vi.advanceTimersByTime(500))
    expect(expanded()).toBe('true')
    fireEvent.pointerLeave(pane())
    act(() => vi.advanceTimersByTime(500))
    expect(expanded()).toBe('false')
  })

  it('a click inside a peek makes it stay', () => {
    vi.useFakeTimers()
    render(<Harness />)
    fireEvent.pointerEnter(pane())
    act(() => vi.advanceTimersByTime(500))
    fireEvent.pointerDown(screen.getByRole('button', { name: 'section' }))
    fireEvent.pointerLeave(pane())
    act(() => vi.advanceTimersByTime(2000))
    expect(expanded()).toBe('true')
  })

  it('clicking a record row keeps it open; a press elsewhere or Escape dismisses it', () => {
    render(<Harness openOnMount />)
    fireEvent.pointerDown(screen.getByText('a record row'))
    expect(expanded()).toBe('true')
    fireEvent.pointerDown(screen.getByText('outside'))
    expect(expanded()).toBe('false')
    fireEvent.click(toggle())
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(expanded()).toBe('false')
  })

  it('tabbing into the sliver opens it', () => {
    render(<Harness />)
    act(() => screen.getByRole('button', { name: 'section' }).focus())
    expect(expanded()).toBe('true')
  })

  it('a double-click pins it - docked, remembered - and another unpins it', () => {
    const { unmount } = render(<Harness />)
    fireEvent.doubleClick(toggle())
    expect(pane().dataset.docked).toBe('true')
    expect(toggle().getAttribute('aria-label')).toBe('Menu (pinned)')
    unmount()
    render(<Harness />)
    expect(pane().dataset.docked).toBe('true')
    fireEvent.doubleClick(toggle())
    expect(pane().dataset.docked).toBe('false')
    expect(expanded()).toBe('false')
  })

  it('Shift+Enter pins it from the keyboard', () => {
    render(<Harness />)
    fireEvent.keyDown(toggle(), { key: 'Enter', shiftKey: true })
    expect(pane().dataset.docked).toBe('true')
  })

  it('pinned but no room: the choice is kept, the pane is a sliver', () => {
    localStorage.setItem('alt-alm.testPinned', 'yes')
    render(<Harness fits={false} />)
    expect(toggle().getAttribute('aria-label')).toBe('Menu (pinned)')
    expect(pane().dataset.docked).toBe('false')
    expect(expanded()).toBe('false')
  })
})

describe('useSidePane defaults', () => {
  function Docked() {
    const pane = useSidePane('testDocked', true, true, undefined, true)
    return <div data-testid="d" data-docked={pane.docked} />
  }

  it('a pane can default to pinned - the preview docks whenever it fits until someone unpins it', () => {
    render(<Docked />)
    expect(screen.getByTestId('d').dataset.docked).toBe('true')
    cleanup()
    localStorage.setItem('alt-alm.testDocked', 'no')
    render(<Docked />)
    expect(screen.getByTestId('d').dataset.docked).toBe('false')
  })
})
