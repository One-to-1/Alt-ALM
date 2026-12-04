import { afterEach, describe, expect, it } from 'vitest'
import { applySurface, glassUnavailable, readSurface } from './theme.ts'

describe('surface style (P7a)', () => {
  afterEach(() => {
    window.localStorage.clear()
    document.documentElement.removeAttribute('data-glass')
  })

  it('defaults to glass', () => {
    expect(readSurface()).toBe('glass')
  })

  it('solid stamps data-glass=off, which is the one hook index.css keys the opaque roles on', () => {
    applySurface('solid')
    expect(document.documentElement.getAttribute('data-glass')).toBe('off')
    expect(readSurface()).toBe('solid')
  })

  it('glass removes the attribute rather than writing a second value CSS would have to know about', () => {
    applySurface('solid')
    applySurface('glass')
    expect(document.documentElement.hasAttribute('data-glass')).toBe(false)
    expect(readSurface()).toBe('glass')
  })

  it('an unknown stored value reads as glass', () => {
    window.localStorage.setItem('alt-alm.surface', 'frosted')
    expect(readSurface()).toBe('glass')
  })

  it('does not throw where matchMedia and CSS.supports are missing', () => {
    expect(typeof glassUnavailable()).toBe('boolean')
  })
})
