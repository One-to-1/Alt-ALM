import { useId, useMemo, useState } from 'react'
import type { BpmElement } from '../api/client.ts'
import type { Node } from './diagram.ts'
import { layout, wrap } from './diagram.ts'

interface Props {
  elements: BpmElement[]
  /** The element picked, by id - drawn with the accent ring. */
  selected: string | null
  onSelect: (el: BpmElement) => void
}

/** Label size as a share of the model's typical shape size; wrapping estimates from it. */
const FONT_SHARE = 0.13

function NodeShape({ n }: { n: Node }) {
  const { x, y, w, h } = n
  const cx = x + w / 2
  const cy = y + h / 2
  switch (n.shape) {
    case 'event':
      return <ellipse cx={cx} cy={cy} rx={w / 2} ry={h / 2} />
    case 'epc-event': {
      const k = Math.min(w / 4, h / 2)
      return (
        <polygon
          points={`${x + k},${y} ${x + w - k},${y} ${x + w},${cy} ${x + w - k},${y + h} ${x + k},${y + h} ${x},${cy}`}
        />
      )
    }
    case 'gateway':
      return <polygon points={`${cx},${y} ${x + w},${cy} ${cx},${y + h} ${x},${cy}`} />
    case 'data': {
      const f = Math.min(10, w / 3, h / 3)
      return <polygon points={`${x},${y} ${x + w - f},${y} ${x + w},${y + f} ${x + w},${y + h} ${x},${y + h}`} />
    }
    case 'activity':
      return <rect x={x} y={y} width={w} height={h} rx={Math.min(8, h / 4)} />
    default:
      return <rect x={x} y={y} width={w} height={h} />
  }
}

/**
 * A Business Model drawn from the geometry ALM stored when it was imported (probe 67) - every shape where ALM put it,
 * nothing laid out by Alt-ALM. Connectors with no points of their own run between their ends' centres; an element
 * with no geometry at all is not drawn (the elements table lists everything). Colour carries no meaning here: shapes
 * follow the element family, and the selected element gets the accent ring.
 */
export function BpmDiagram({ elements, selected, onSelect }: Props) {
  const [fit, setFit] = useState(true)
  const marker = useId().replace(/:/g, '')
  const { lanes, nodes, edges, box, unplaced, unit } = useMemo(() => layout(elements), [elements])
  const font = unit * FONT_SHARE
  const CHAR = font * 0.56
  const LINE = font * 1.25

  if (!box) {
    return <p className="analysis-muted">ALM stored no diagram geometry for this model; its elements are listed below.</p>
  }

  const label = (n: Node, lane: boolean) => {
    const name = n.el.name ?? ''
    if (!name) return null
    if (lane) {
      return (
        <text className="bpm-lane-label" x={n.x + font * 0.5} y={n.y + font * 1.3} fontSize={font}>
          {wrap(name, Math.max(4, Math.floor((n.w - font) / CHAR)), 1)[0]}
        </text>
      )
    }
    const lines = wrap(name, Math.max(3, Math.floor((n.w - font) / CHAR)), Math.max(1, Math.floor((n.h - font * 0.4) / LINE)))
    const top = n.y + n.h / 2 - ((lines.length - 1) * LINE) / 2
    return (
      <text className="bpm-label" x={n.x + n.w / 2} textAnchor="middle" fontSize={font}>
        {lines.map((l, i) => (
          <tspan key={i} x={n.x + n.w / 2} y={top + i * LINE} dominantBaseline="middle">
            {l}
          </tspan>
        ))}
      </text>
    )
  }

  const pick = (el: BpmElement) => (e: React.MouseEvent | React.KeyboardEvent) => {
    if ('key' in e && e.key !== 'Enter' && e.key !== ' ') return
    e.preventDefault()
    onSelect(el)
  }

  return (
    <figure className="bpm-diagram">
      <figcaption className="summary-chart-caption">
        <span className="analysis-muted">
          {nodes.length} shapes, {edges.length} connectors as ALM placed them
          {unplaced.length > 0 && ` · ${unplaced.length} without a position, listed below`}
        </span>
        <button type="button" className="btn summary-chart-toggle" onClick={() => setFit((f) => !f)}>
          {fit ? 'Actual size' : 'Fit to width'}
        </button>
      </figcaption>
      <div className={`bpm-canvas${fit ? '' : ' is-actual'}`}>
        <svg
          viewBox={box.join(' ')}
          width={fit ? '100%' : box[2]}
          height={fit ? undefined : box[3]}
          // Fit: as wide as the pane but never taller than most of the window - the viewBox letterboxes the rest.
          style={fit ? { maxWidth: `${box[2]}px`, maxHeight: '70vh', aspectRatio: `${box[2]} / ${box[3]}` } : undefined}
          role="img"
          aria-label={`Diagram: ${nodes.length} shapes and ${edges.length} connectors. The elements table lists them all.`}
        >
          <defs>
            <marker
              id={marker}
              viewBox="0 0 10 10"
              refX="9"
              refY="5"
              markerUnits="userSpaceOnUse"
              markerWidth={unit * 0.12}
              markerHeight={unit * 0.12}
              orient="auto-start-reverse"
            >
              <path d="M0,0 L10,5 L0,10 z" className="bpm-arrow" />
            </marker>
          </defs>
          {lanes.map((n) => (
            <g key={`l${n.el.id ?? n.el.guid}`} className="bpm-lane">
              <rect x={n.x} y={n.y} width={n.w} height={n.h} />
              {label(n, true)}
              {n.el.name && <title>{n.el.name}</title>}
            </g>
          ))}
          {edges.map((e, i) => (
            <polyline
              key={`e${e.el.id ?? i}`}
              className={`bpm-edge${e.directed ? '' : ' is-association'}`}
              points={e.points.map((p) => p.join(',')).join(' ')}
              markerEnd={e.directed ? `url(#${marker})` : undefined}
            />
          ))}
          {nodes.map((n) => (
            <g
              key={`n${n.el.id ?? n.el.guid}`}
              className={`bpm-node bpm-${n.shape}${selected !== null && n.el.id === selected ? ' is-selected' : ''}`}
              tabIndex={0}
              role="button"
              aria-label={`${n.el.name ?? 'Unnamed'} (${n.el.type ?? 'element'})`}
              onClick={pick(n.el)}
              onKeyDown={pick(n.el)}
            >
              <NodeShape n={n} />
              {label(n, false)}
              <title>{n.el.name ?? n.el.type ?? ''}</title>
            </g>
          ))}
        </svg>
      </div>
    </figure>
  )
}
