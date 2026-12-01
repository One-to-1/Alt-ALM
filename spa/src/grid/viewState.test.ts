import { afterEach, describe, expect, it } from 'vitest'
import { EMPTY_VIEW, parseView, readView, serializeView, writeView } from './viewState.ts'

/** The saved grid view (#154–156, #158): what is stored, and what a paste is allowed to bring in. */

afterEach(() => window.localStorage.clear())

describe('saved grid views', () => {
  it('round-trips per project AND module, and never leaks between them', () => {
    writeView('D/P1', 'defects', { filters: { status: 'Open' }, sort: 'severity', desc: true })
    expect(readView('D/P1', 'defects')).toEqual({ filters: { status: 'Open' }, sort: 'severity', desc: true })
    expect(readView('D/P2', 'defects')).toEqual(EMPTY_VIEW)
    expect(readView('D/P1', 'requirements')).toEqual(EMPTY_VIEW)
  })

  it('a view back at the defaults is removed rather than stored', () => {
    writeView('D/P1', 'defects', { filters: { status: 'Open' }, sort: 'id', desc: false })
    writeView('D/P1', 'defects', EMPTY_VIEW)
    expect(window.localStorage.length).toBe(0)
  })

  it('a corrupt or hand-edited entry falls back instead of breaking the grid', () => {
    window.localStorage.setItem('alt-alm.view.D/P1.defects', '{not json')
    expect(readView('D/P1', 'defects')).toEqual(EMPTY_VIEW)
    window.localStorage.setItem(
      'alt-alm.view.D/P1.defects',
      JSON.stringify({ filters: { status: 'Open', bad: 'x]y', empty: ' ', n: 5 }, sort: 7, desc: 'yes' }),
    )
    // Only the well-formed filter survives; a value ALM's grammar cannot carry is dropped.
    expect(readView('D/P1', 'defects')).toEqual({ filters: { status: 'Open' }, sort: 'id', desc: false })
  })
})

describe('copy/paste filter settings', () => {
  const FIELDS = ['id', 'name', 'status', 'severity']

  it('pastes what was copied, for the same module', () => {
    const text = serializeView('defects', { filters: { status: 'Open' }, sort: 'severity', desc: true })
    expect(parseView(text, 'defects', FIELDS)).toEqual({
      ok: true,
      view: { filters: { status: 'Open' }, sort: 'severity', desc: true },
      dropped: [],
    })
  })

  it('refuses settings copied from another module, saying which', () => {
    const text = serializeView('requirements', { filters: {}, sort: 'id', desc: false })
    expect(parseView(text, 'defects', FIELDS)).toEqual({
      ok: false,
      reason: 'These settings are for requirements, not defects.',
    })
  })

  it('⚠️ drops and names filters on fields this project does not have; an unknown sort falls back', () => {
    const text = serializeView('defects', {
      filters: { status: 'Open', 'user-07': 'x' },
      sort: 'user-09',
      desc: true,
    })
    expect(parseView(text, 'defects', FIELDS)).toEqual({
      ok: true,
      view: { filters: { status: 'Open' }, sort: 'id', desc: false },
      dropped: ['user-07'],
    })
  })

  it('refuses text that is not ours', () => {
    expect(parseView('hello', 'defects', FIELDS).ok).toBe(false)
    expect(parseView('{"filters":{}}', 'defects', FIELDS).ok).toBe(false)
  })
})
