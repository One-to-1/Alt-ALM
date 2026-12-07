import { useEffect, useState } from 'react'
import type { ModuleItem, ModuleRail as Rail } from '../api/client.ts'
import { fetchModules } from '../api/client.ts'
import {
  BarChart, Beaker, Book, Box, Bug, Flag, Flow, Home, Play, Requirement, Spark, Stack, Tiles,
} from './icons.tsx'
import './ModuleRail.css'

/**
 * One glyph per module key (the server's keys, not labels — labels are ALM's and may be localized).
 * A key with no glyph gets an empty slot of the same width, so labels stay aligned rather than the
 * rail guessing an icon for a module it has not seen.
 */
const GLYPH: Record<string, (p: { className?: string }) => React.ReactNode> = {
  homepage: Home,
  'analysis-view': BarChart,
  'dashboard-view': Tiles,
  releases: Flag,
  libraries: Book,
  requirements: Requirement,
  'business-models': Flow,
  'test-resources': Box,
  tests: Beaker,
  'test-sets': Stack,
  runs: Play,
  defects: Bug,
  generator: Spark,
}

function Glyph({ moduleKey }: { moduleKey: string }) {
  const G = GLYPH[moduleKey]
  return G ? <G className="rail-module-icon" /> : <span className="rail-module-icon" aria-hidden="true" />
}

interface Props {
  /** The collection, or panel key, currently open. */
  active: string
  /** Collections this build actually renders a screen for. */
  rendered: readonly string[]
  onSelect: (collection: string) => void
}

/**
 * ALM's left navigation rail — Dashboard / Management / Requirements / Testing / Defects.
 *
 * <h2>Nothing here is a dead link, and that is the whole design</h2>
 *
 * The stock rail lists modules Alt-ALM cannot open, and they are not all unavailable for the same
 * reason. An entry is disabled for one of three reasons, and they are rendered differently because
 * they mean different things to whoever is reading:
 *
 * - **Not built** — a documented read path exists and nobody has written the screen. It will arrive.
 * - **Needs the OTA sidecar** — reachable only over COM, so it stays unavailable in any deployment
 *   without the Windows sidecar, however much of Alt-ALM gets built.
 * - **No API** — no documented endpoint reaches it at all. Libraries is this. It is not waiting on
 *   anyone.
 *
 * Showing all three as a generic greyed-out item would promise, of the third kind, something the
 * documented API cannot deliver. Every disabled entry carries the evidence for its verdict in its
 * tooltip, so "why can't I click this" is answerable without reading a probe log.
 *
 * <h2>Two conditions to be navigable</h2>
 *
 * The server says whether the API can reach an entry; this component knows whether the SPA has a
 * screen for it. Both must hold. Neither side can answer alone, which is why `rendered` is a prop
 * rather than something the server tries to guess.
 */
export function ModuleRail({ active, rendered, onSelect }: Props) {
  const [rail, setRail] = useState<Rail | null>(null)

  useEffect(() => {
    let cancelled = false
    fetchModules()
      .then((r) => {
        if (!cancelled) setRail(r)
      })
      .catch(() => {
        // A rail that failed to load leaves the module bar as the only navigation, which still
        // works. Failing the whole app over the nav would be worse than losing it.
        if (!cancelled) setRail(null)
      })
    return () => {
      cancelled = true
    }
  }, [])

  if (!rail) return null

  // One module in the Tab order - the current one, else the first that opens - and the arrows move between them
  // (critique 2026-12-04: Tab walked all twenty to get past the menu).
  const open = rail.groups.flatMap((g) => g.items).filter((item) => navigable(item, rendered))
  const tabStop = (open.find((item) => target(item) === active) ?? open[0])?.key

  return (
    <nav
      className="rail-modules"
      aria-label="Modules"
      onKeyDown={(e) => {
        const step = { ArrowDown: 1, ArrowUp: -1, Home: -Infinity, End: Infinity }[e.key]
        if (step === undefined || e.altKey || e.ctrlKey || e.metaKey || e.shiftKey) return
        const buttons = Array.from(e.currentTarget.querySelectorAll<HTMLButtonElement>('button.rail-module'))
        const i = buttons.indexOf(document.activeElement as HTMLButtonElement)
        if (i < 0) return
        e.preventDefault()
        const j = Number.isFinite(step) ? Math.max(0, Math.min(buttons.length - 1, i + step)) : step < 0 ? 0 : buttons.length - 1
        buttons[j]?.focus()
      }}
    >
      {rail.groups.map((group, i) => (
        <div className="rail-modules-group" key={group.name || `ungrouped-${i}`}>
          {group.name && <h2 className="rail-modules-heading">{group.name}</h2>}
          <ul className="rail-modules-list">
            {group.items.map((item) => (
              <ModuleEntry
                key={item.key}
                item={item}
                active={active}
                rendered={rendered}
                onSelect={onSelect}
                tabStop={item.key === tabStop}
              />
            ))}
          </ul>
        </div>
      ))}
    </nav>
  )
}

interface EntryProps {
  item: ModuleItem
  active: string
  rendered: readonly string[]
  onSelect: (collection: string) => void
  tabStop: boolean
}

// A panel entry (the record generator) names no collection; its key is what opens it. ⚠️ The key
// is never sent to /api/grid — App routes it to a panel before any collection handling.
function target(item: ModuleItem): string {
  return item.collection || item.key
}

function navigable(item: ModuleItem, rendered: readonly string[]): boolean {
  return item.reach === 'READABLE' && rendered.includes(target(item))
}

function ModuleEntry({ item, active, rendered, onSelect, tabStop }: EntryProps) {
  const isActive = navigable(item, rendered) && target(item) === active

  if (navigable(item, rendered)) {
    return (
      <li>
        <button
          type="button"
          className={`rail-module${isActive ? ' is-active' : ''}`}
          aria-current={isActive ? 'page' : undefined}
          tabIndex={tabStop ? 0 : -1}
          // The whole name while the menu is a sliver of glyphs (App.css .app-side.is-sliver).
          title={item.label}
          onClick={() => onSelect(target(item))}
        >
          <span className="rail-module-label">
            <Glyph moduleKey={item.key} />
            <span className="rail-module-text">{item.label}</span>
          </span>
        </button>
      </li>
    )
  }

  // The API can reach it but this build has no screen — a different sentence from the server's.
  const noScreen = item.reach === 'READABLE'
  const state = noScreen ? 'BUILDABLE' : item.reach
  const reason = noScreen
    ? 'The read path works; this build has no screen for it yet.'
    : item.reason

  return (
    <li>
      <span
        className={`rail-module is-disabled state-${state.toLowerCase()}`}
        aria-disabled="true"
        title={`${item.label} — ${BADGE[state]}. ${reason}`}
      >
        <span className="rail-module-label">
          <Glyph moduleKey={item.key} />
          <span className="rail-module-text">{item.label}</span>
        </span>
        <span className="rail-module-badge">{BADGE[state]}</span>
      </span>
    </li>
  )
}

/**
 * The short form of each verdict.
 *
 * Worded so the three are not interchangeable at a glance: "not yet" is a schedule, "sidecar" is a
 * deployment requirement, "no API" is a permanent property of the product.
 */
const BADGE: Record<string, string> = {
  BUILDABLE: 'not yet',
  NEEDS_SIDECAR: 'sidecar',
  NO_API: 'no API',
}
