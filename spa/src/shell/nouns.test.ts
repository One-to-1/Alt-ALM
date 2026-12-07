import { describe, expect, it } from 'vitest'
import { capitalised, recordNoun } from './nouns.ts'

describe('recordNoun', () => {
  it('turns REST collection names into words', () => {
    expect(recordNoun('test-sets')).toBe('test set')
    expect(recordNoun('test-sets', true)).toBe('test sets')
    expect(recordNoun('defects')).toBe('defect')
    expect(capitalised(recordNoun('test-set-folders'))).toBe('Test set folder')
  })

  it('names the link collections by what they mean', () => {
    expect(recordNoun('req-traces', true)).toBe('traceability links')
    expect(recordNoun('requirement-coverages')).toBe('coverage link')
  })
})
