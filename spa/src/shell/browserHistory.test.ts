import { afterEach, describe, expect, it } from 'vitest'
import { entryDepth, isPanelEntry, planPop, pushEntry, unmarkPanel } from './browserHistory.ts'

afterEach(() => {
  window.history.replaceState(null, '', '/')
})

describe('browser history', () => {
  it('reads a depth only from a stamp the app wrote', () => {
    expect(entryDepth(null)).toBe(0)
    expect(entryDepth({ altalmDepth: 3 })).toBe(3)
    expect(entryDepth({ altalmDepth: -1 })).toBe(0)
    expect(entryDepth({ altalmDepth: '2' })).toBe(0)
    expect(entryDepth('x')).toBe(0)
  })

  it('pushes a stamped entry at the current address and keeps what else the state held', () => {
    window.history.replaceState({ other: 1 }, '', '/?module=defects')
    const before = window.history.length
    pushEntry(4, true)
    expect(window.history.length).toBe(before + 1)
    expect(window.history.state).toEqual({ other: 1, altalmDepth: 4, altalmPanel: true })
    expect(window.location.search).toBe('?module=defects')
    expect(isPanelEntry(window.history.state)).toBe(true)
    unmarkPanel()
    expect(isPanelEntry(window.history.state)).toBe(false)
    expect(entryDepth(window.history.state)).toBe(4)
  })

  it('plans a pop against the stack', () => {
    // Stack of 3 steps over base 2: entries 2..5.
    expect(planPop(4, 2, 3)).toEqual({ kind: 'pop', steps: 1 })
    expect(planPop(2, 2, 3)).toEqual({ kind: 'pop', steps: 3 })
    // The step itself: a panel entry popped, or Forward back onto it.
    expect(planPop(5, 2, 3)).toEqual({ kind: 'address', pad: 0, reset: false })
    // Forward past the stack.
    expect(planPop(7, 2, 3)).toEqual({ kind: 'address', pad: 2, reset: false })
    // Before the stack began (a project switch or a reload).
    expect(planPop(1, 2, 3)).toEqual({ kind: 'address', pad: 0, reset: true })
    expect(planPop(0, 0, 0)).toEqual({ kind: 'address', pad: 0, reset: false })
  })
})
