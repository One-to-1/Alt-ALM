import type { BpmElement } from '../api/client.ts'

/** How an element is drawn, from ALM's element type (probe 67: bpmn_* and epc_* families). */
export type Shape = 'lane' | 'connector' | 'event' | 'epc-event' | 'gateway' | 'data' | 'activity' | 'box'

export function shapeOf(type: string | null): Shape {
  const t = (type ?? '').toLowerCase()
  if (t.includes('swimline') || t.includes('_pool') || t.includes('_lane')) return 'lane'
  if (t.includes('connector') || t.includes('flow') || t.includes('association')) return 'connector'
  if (t.startsWith('epc_event')) return 'epc-event'
  if (t.includes('event')) return 'event'
  if (t.includes('gateway')) return 'gateway'
  if (t.includes('data_object') || t.includes('epc_list')) return 'data'
  if (t.includes('activity') || t.includes('function')) return 'activity'
  return 'box'
}

/** Connectors without an arrowhead: associations link, they do not flow. */
export function isDirected(type: string | null): boolean {
  return !(type ?? '').toLowerCase().includes('association')
}

export interface Node {
  el: BpmElement
  shape: Exclude<Shape, 'connector'>
  x: number
  y: number
  w: number
  h: number
}

export interface Edge {
  el: BpmElement
  points: [number, number][]
  directed: boolean
}

export interface Layout {
  lanes: Node[]
  nodes: Node[]
  edges: Edge[]
  /** viewBox: [minX, minY, width, height], padded. Null when nothing has geometry. */
  box: [number, number, number, number] | null
  /** Elements with no geometry at all - listed, never placed by guesswork. */
  unplaced: BpmElement[]
  /**
   * The model's typical shape size (median of each shape's shorter side), in its own units. Imported diagrams use
   * wildly different units - a median shape height of ~200 in one model and ~36,000 in another (probe 67) - so
   * labels and arrowheads are sized from this, never in fixed user units.
   */
  unit: number
}

const PAD = 16

/**
 * Places ALM's elements where ALM stored them. A connector with no points of its own runs between its two ends'
 * centres when both are placed; otherwise it is left unplaced rather than drawn somewhere invented.
 */
export function layout(elements: BpmElement[]): Layout {
  const lanes: Node[] = []
  const nodes: Node[] = []
  const unplaced: BpmElement[] = []
  const byGuid = new Map<string, Node>()
  for (const el of elements) {
    const shape = shapeOf(el.type)
    if (shape === 'connector') continue
    if (el.x === null || el.y === null || el.width === null || el.height === null || el.width <= 0 || el.height <= 0) {
      unplaced.push(el)
      continue
    }
    const n: Node = { el, shape, x: el.x, y: el.y, w: el.width, h: el.height }
    ;(shape === 'lane' ? lanes : nodes).push(n)
    if (el.guid) byGuid.set(el.guid, n)
  }
  const edges: Edge[] = []
  for (const el of elements) {
    if (shapeOf(el.type) !== 'connector') continue
    let points = el.points
    if (points.length < 2) {
      const a = end(byGuid, el.source)
      const b = end(byGuid, el.target)
      if (!a || !b) {
        unplaced.push(el)
        continue
      }
      // Centre to centre, trimmed to each shape's box - ending at the centre would bury the arrowhead.
      const ca: [number, number] = [a.x + a.w / 2, a.y + a.h / 2]
      const cb: [number, number] = [b.x + b.w / 2, b.y + b.h / 2]
      points = [toBorder(a, ca, cb), toBorder(b, cb, ca)]
    }
    edges.push({ el, points, directed: isDirected(el.type) })
  }

  // Framed on the shapes and connectors: imported lanes can run far past the flow (probe 67 - a BPMN model's lanes
  // were many times wider than everything in them), and framing on them squashes the diagram into a corner. Lanes
  // frame only a model with nothing else placed.
  const xs: number[] = []
  const ys: number[] = []
  for (const n of nodes.length > 0 || edges.length > 0 ? nodes : lanes) {
    xs.push(n.x, n.x + n.w)
    ys.push(n.y, n.y + n.h)
  }
  for (const e of edges)
    for (const [x, y] of e.points) {
      xs.push(x)
      ys.push(y)
    }
  const box: Layout['box'] =
    xs.length === 0
      ? null
      : [
          Math.min(...xs) - PAD,
          Math.min(...ys) - PAD,
          Math.max(...xs) - Math.min(...xs) + 2 * PAD,
          Math.max(...ys) - Math.min(...ys) + 2 * PAD,
        ]
  // Big shapes first, so a pool never hides a lane drawn inside it.
  lanes.sort((a, b) => b.w * b.h - a.w * a.h)
  const sides = nodes.map((n) => Math.min(n.w, n.h)).sort((a, b) => a - b)
  const unit = sides.length > 0 ? sides[Math.floor(sides.length / 2)] : 40
  return { lanes, nodes, edges, box, unplaced, unit }
}

/** Where the line from a shape's centre toward `toward` leaves the shape's box. */
function toBorder(n: Node, centre: [number, number], toward: [number, number]): [number, number] {
  const dx = toward[0] - centre[0]
  const dy = toward[1] - centre[1]
  if (dx === 0 && dy === 0) return centre
  const t = Math.min(dx === 0 ? Infinity : n.w / 2 / Math.abs(dx), dy === 0 ? Infinity : n.h / 2 / Math.abs(dy))
  return [centre[0] + dx * Math.min(1, t), centre[1] + dy * Math.min(1, t)]
}

/**
 * A connector end names its shape by GUID - exactly in BPMN, but in EPC as `<GUID>_<occurrence>` (probe 67: every
 * EPC connector's ends resolved only by the part before the underscore).
 */
function end(byGuid: Map<string, Node>, ref: string | null): Node | undefined {
  if (!ref) return undefined
  return byGuid.get(ref) ?? byGuid.get(ref.split('_')[0])
}

/** Splits a name into lines of about `perLine` characters, at most `max` lines, the last one ellipsised. */
export function wrap(text: string, perLine: number, max: number): string[] {
  const words = text.split(/\s+/).filter(Boolean)
  const lines: string[] = []
  let line = ''
  for (const w of words) {
    const next = line ? `${line} ${w}` : w
    if (next.length <= perLine || !line) line = next
    else {
      lines.push(line)
      line = w
    }
  }
  if (line) lines.push(line)
  if (lines.length <= max) return lines.map((l) => (l.length > perLine ? `${l.slice(0, Math.max(1, perLine - 1))}…` : l))
  const kept = lines.slice(0, Math.max(1, max))
  const last = kept[kept.length - 1]
  kept[kept.length - 1] = `${last.slice(0, Math.max(1, perLine - 1))}…`
  return kept
}
