import { describe, expect, it } from 'vitest'
import type { BpmElement } from '../api/client.ts'
import { layout, shapeOf, wrap } from './diagram.ts'

/** Probe 67's element types and geometry - invented names and numbers. */
function el(over: Partial<BpmElement>): BpmElement {
  return {
    id: null, guid: null, name: null, type: null, subtype: null, x: null, y: null, width: null, height: null,
    points: [], source: null, target: null, pool: null, lane: null, embeddedIn: null, visible: null, testable: null,
    status: null, requirementId: null, ...over,
  }
}

describe('shapeOf', () => {
  it('maps ALM’s BPMN and EPC element types to a shape family', () => {
    expect(shapeOf('bpmn_swimline_pool')).toBe('lane')
    expect(shapeOf('bpmn_swimline_lane')).toBe('lane')
    expect(shapeOf('bpmn_connector_sequenceflow')).toBe('connector')
    expect(shapeOf('epc_connector_arrow')).toBe('connector')
    expect(shapeOf('bpmn_event_start_plain')).toBe('event')
    expect(shapeOf('epc_event')).toBe('epc-event')
    expect(shapeOf('bpmn_gateway_parallel')).toBe('gateway')
    expect(shapeOf('epc_gateway_xor')).toBe('gateway')
    expect(shapeOf('bpmn_data_object')).toBe('data')
    expect(shapeOf('bpmn_activity_task_subprocesses_collapsed')).toBe('activity')
    expect(shapeOf('epc_function')).toBe('activity')
    expect(shapeOf('epc_processinterface')).toBe('box')
    expect(shapeOf(null)).toBe('box')
  })
})

describe('layout', () => {
  const a = el({ id: '1', guid: 'a', type: 'bpmn_activity_task', x: 100, y: 50, width: 80, height: 40 })
  const b = el({ id: '2', guid: 'b', type: 'bpmn_event_end_plain', x: 300, y: 55, width: 30, height: 30 })
  const pool = el({ id: '3', guid: 'p', type: 'bpmn_swimline_pool', x: 80, y: 20, width: 300, height: 100 })

  it('places every shape where ALM stored it, framed on the shapes - a lane may run past the frame', () => {
    const l = layout([a, b, pool])
    expect(l.nodes.map((n) => n.el.id)).toEqual(['1', '2'])
    expect(l.lanes.map((n) => n.el.id)).toEqual(['3'])
    expect(l.box).toEqual([84, 34, 262, 72])
    // With nothing but lanes, the lanes frame it.
    expect(layout([pool]).box).toEqual([64, 4, 332, 132])
  })

  it('a connector uses its own points, else runs centre to centre; without either it is left unplaced', () => {
    const own = el({ id: '4', type: 'bpmn_connector_sequenceflow', points: [[180, 70], [300, 70]] })
    const derived = el({ id: '5', type: 'bpmn_connector_bidirectedassociation', source: 'a', target: 'b' })
    const lost = el({ id: '6', type: 'epc_connector_arrow', source: 'a', target: 'nowhere' })
    const l = layout([a, b, own, derived, lost])
    expect(l.edges.map((e) => e.el.id)).toEqual(['4', '5'])
    // Centre to centre, trimmed to each box: a's right edge (180) to b's left edge (300).
    expect(l.edges[1].points).toEqual([[180, 70], [300, 70]])
    expect(l.edges[1].directed).toBe(false)
    expect(l.edges[0].directed).toBe(true)
    expect(l.unplaced.map((e) => e.id)).toEqual(['6'])
  })

  it('an element with no geometry is unplaced, never guessed; nothing placed means no box', () => {
    const l = layout([el({ id: '7', type: 'epc_event' })])
    expect(l.unplaced).toHaveLength(1)
    expect(l.box).toBeNull()
  })
})

describe('wrap', () => {
  it('breaks at words, caps the lines, and marks what it cut', () => {
    expect(wrap('Check credit limit', 10, 3)).toEqual(['Check', 'credit', 'limit'])
    expect(wrap('Check credit limit', 10, 2)).toEqual(['Check', 'credit…'])
    expect(wrap('Supercalifragilistic', 8, 2)).toEqual(['Superca…'])
  })
})

describe('connector ends and units', () => {
  it('an EPC end is <GUID>_<occurrence> and resolves by the GUID part (probe 67)', () => {
    const a = el({ id: '1', guid: 'g-a', type: 'epc_function', x: 0, y: 0, width: 200, height: 100 })
    const b = el({ id: '2', guid: 'g-b', type: 'epc_event', x: 0, y: 300, width: 200, height: 100 })
    const c = el({ id: '3', type: 'epc_connector_arrow', source: 'g-a_occ.1--', target: 'g-b_occ.2--' })
    const l = layout([a, b, c])
    expect(l.edges[0].points).toEqual([[100, 100], [100, 300]])
    expect(l.unplaced).toHaveLength(0)
  })

  it('the unit is the median shape’s shorter side, so labels scale with the model', () => {
    const shapes = [40, 100, 36000].map((s, i) =>
      el({ id: String(i), guid: `g${i}`, type: 'bpmn_activity_task', x: 0, y: 0, width: s * 2, height: s }),
    )
    expect(layout(shapes).unit).toBe(100)
  })
})
