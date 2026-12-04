import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { act, cleanup, fireEvent, render, screen } from '@testing-library/react'
import { useSidePane } from './useSidePane.ts'
import { PaneToggle } from './PaneToggle.tsx'

/** The menu / preview side panes (user, 2026-12-04): slide over the main pane, dock when pinned and there is room. */

function Harness({ fits = true, side = 'left' as 'left' | 'right' }) {
  const pane = useSidePane('testPinned', side, fits)
  return (
    <div className="app-body">
      <PaneToggle pane={pane} name="Menu" icon={null} />
      <div
        ref={pane.paneRef}
        data-testid="pane"
        data-docked={pane.docked}
        data-shown={pane.shown}
        onPointerEnter={pane.onPointerEnter}
        onPointerLeave={pane.onPointerLeave}
      >
        <input aria-label="field" />
      </div>
      <p>outside</p>
    </div>
  )
}

const pane = () => screen.getByTestId('pane')
const toggle = () => screen.getByRole('button', { name: /Menu/ })

beforeEach(() => localStorage.clear())
afterEach(() => {
  cleanup()
  vi.useRealTimers()
  vi.restoreAllMocks()
})

describe('useSidePane', () => {
  it('a click slides it in and out; it starts unpinned and hidden', () => {
    render(<Harness />)
    expect(pane().dataset.shown).toBe('false')
    fireEvent.click(toggle())
    expect(pane().dataset.shown).toBe('true')
    expect(toggle().getAttribute('aria-expanded')).toBe('true')
    fireEvent.click(toggle())
    expect(pane().dataset.shown).toBe('false')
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
    expect(pane().dataset.shown).toBe('false')
  })

  it('Shift+Enter pins it from the keyboard', () => {
    render(<Harness />)
    fireEvent.keyDown(toggle(), { key: 'Enter', shiftKey: true })
    expect(pane().dataset.docked).toBe('true')
  })

  it('pinned but no room: the choice is kept, the pane floats', () => {
    localStorage.setItem('alt-alm.testPinned', 'yes')
    render(<Harness fits={false} />)
    expect(toggle().getAttribute('aria-label')).toBe('Menu (pinned)')
    expect(pane().dataset.docked).toBe('false')
    expect(pane().dataset.shown).toBe('false')
  })

  it('Escape or a press elsewhere sends a slid-in pane away; a press inside does not', () => {
    render(<Harness />)
    fireEvent.click(toggle())
    fireEvent.pointerDown(screen.getByLabelText('field'))
    expect(pane().dataset.shown).toBe('true')
    fireEvent.pointerDown(screen.getByText('outside'))
    expect(pane().dataset.shown).toBe('false')
    fireEvent.click(toggle())
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(pane().dataset.shown).toBe('false')
  })

  it('resting the pointer at its window edge slides it in; passing by does not', () => {
    vi.useFakeTimers()
    // jsdom lays nothing out; give the pane's container (the app body) a height for the in-body check.
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockReturnValue(new DOMRect(0, 0, 1000, 800))
    render(<Harness side="left" />)
    fireEvent.pointerMove(document, { clientX: 1, clientY: 10, buttons: 0 })
    fireEvent.pointerMove(document, { clientX: 300, clientY: 10, buttons: 0 })
    act(() => vi.advanceTimersByTime(500))
    expect(pane().dataset.shown).toBe('false')
    fireEvent.pointerMove(document, { clientX: 1, clientY: 10, buttons: 0 })
    act(() => vi.advanceTimersByTime(500))
    expect(pane().dataset.shown).toBe('true')
  })

  it('leaving it slides it away - unless a field in it is being typed into', () => {
    vi.useFakeTimers()
    render(<Harness />)
    fireEvent.click(toggle())
    screen.getByLabelText('field').focus()
    fireEvent.pointerLeave(pane())
    act(() => vi.advanceTimersByTime(1000))
    expect(pane().dataset.shown).toBe('true')
    screen.getByLabelText('field').blur()
    fireEvent.pointerLeave(pane())
    act(() => vi.advanceTimersByTime(1000))
    expect(pane().dataset.shown).toBe('false')
  })
})
