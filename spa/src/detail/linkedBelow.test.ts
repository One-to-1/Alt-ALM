import { describe, expect, it } from 'vitest'
import { linkedBelow } from './linkedBelow.ts'

const row = (type: string) => ({ values: { 'second-endpoint-type': [type] } })

describe('linkedBelow (probe 54)', () => {
  it("names the lower record a run's or instance's rolled-up defect link belongs to", () => {
    expect(linkedBelow('defect-links', 'runs', row('run-step'))).toBe('run-step')
    expect(linkedBelow('defect-links', 'test-instances', row('run'))).toBe('run')
    expect(linkedBelow('defect-links', 'test-instances', row('run-step'))).toBe('run-step')
  })

  it("is null for the record's own link, and for every other tab", () => {
    expect(linkedBelow('defect-links', 'runs', row('run'))).toBeNull()
    expect(linkedBelow('defect-links', 'test-instances', row('test-instance'))).toBeNull()
    // From a defect, the far end is never the defect: no roll-up, every row stays unlinkable.
    expect(linkedBelow('defect-links', 'defects', row('requirement'))).toBeNull()
    expect(linkedBelow('requirement-coverages', 'runs', row('run-step'))).toBeNull()
    expect(linkedBelow('defect-links', 'runs', { values: {} })).toBeNull()
  })
})
