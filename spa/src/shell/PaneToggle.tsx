import type { ReactNode } from 'react'
import type { SidePane } from './useSidePane.ts'

/**
 * The button that drives a {@link SidePane}: a click slides the pane in or out, a double-click pins it
 * (user, 2026-12-04). A double-click is a mouse gesture, so Shift+Enter does the same from the keyboard
 * and the title says so.
 */
export function PaneToggle({ pane, name, icon }: { pane: SidePane; name: string; icon: ReactNode }) {
  return (
    <button
      ref={pane.toggleRef}
      type="button"
      className={`btn btn-quiet app-panetoggle${pane.pinned ? ' is-pinned' : ''}`}
      aria-expanded={pane.expanded}
      aria-label={pane.pinned ? `${name} (pinned)` : name}
      title={
        pane.pinned
          ? `${name} is pinned. Double-click (or Shift+Enter) to unpin it.`
          : `Show the ${name.toLowerCase()}. Double-click (or Shift+Enter) to pin it.`
      }
      onClick={(e) => {
        if (e.shiftKey) pane.togglePin()
        else if (!pane.docked) pane.toggle()
      }}
      onDoubleClick={pane.togglePin}
      onKeyDown={(e) => {
        if (e.key === 'Enter' && e.shiftKey) {
          e.preventDefault()
          pane.togglePin()
        }
      }}
    >
      {icon}
    </button>
  )
}
