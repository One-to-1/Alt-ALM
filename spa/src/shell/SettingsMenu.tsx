import { useEffect, useId, useRef, useState } from 'react'
import type { ReactNode } from 'react'
import { Gear, GlassPanes, KeyboardIcon, Monitor, Moon, SolidPane, Sun } from './icons.tsx'
import { SURFACES, THEMES, type Surface, type Theme } from './theme.ts'
import { DENSITIES, type Density } from './density.ts'
import './SettingsMenu.css'


const THEME_LABEL: Record<Theme, string> = { system: 'System', light: 'Light', dark: 'Dark' }
const THEME_ICON: Record<Theme, ReactNode> = { system: <Monitor />, light: <Sun />, dark: <Moon /> }

/**
 * The top bar's appearance controls behind one cog (user, 2026-12-09: "collapse all the top right things into a
 * settings menu"). Theme, pane style, row density and the shortcut sheet; the project picker stays in the bar - it is
 * where you are, not how it looks.
 *
 * A disclosure, not a role="menu": it holds toggle groups, which a menu's arrow-key model would fight. Esc or a press
 * outside closes it and puts focus back on the cog.
 */
export function SettingsMenu({
  theme,
  onTheme,
  surface,
  onSurface,
  noGlass,
  density,
  onDensity,
  onShortcuts,
}: {
  theme: Theme
  onTheme: (t: Theme) => void
  surface: Surface
  onSurface: (s: Surface) => void
  /** The OS asks for reduced transparency, or the browser cannot blur: panes are solid whatever is picked. */
  noGlass: boolean
  density: Density
  onDensity: (d: Density) => void
  onShortcuts: () => void
}) {
  const [open, setOpen] = useState(false)
  const buttonRef = useRef<HTMLButtonElement | null>(null)
  const panelRef = useRef<HTMLDivElement | null>(null)
  const panelId = useId()

  useEffect(() => {
    if (!open) return
    panelRef.current?.querySelector<HTMLElement>('button:not(:disabled)')?.focus()
    const onDown = (e: PointerEvent) => {
      const t = e.target as Node
      if (!panelRef.current?.contains(t) && !buttonRef.current?.contains(t)) setOpen(false)
    }
    document.addEventListener('pointerdown', onDown)
    return () => document.removeEventListener('pointerdown', onDown)
  }, [open])

  const close = () => {
    setOpen(false)
    buttonRef.current?.focus()
  }

  const glassNote = 'Your system asks for reduced transparency, or this browser cannot blur, so panes stay solid.'

  return (
    <div className="settings">
      <button
        ref={buttonRef}
        type="button"
        className={`app-themebtn app-keysbtn${open ? ' is-active' : ''}`}
        aria-label="Settings"
        title="Settings"
        aria-expanded={open}
        aria-controls={panelId}
        onClick={() => setOpen((o) => !o)}
      >
        <Gear />
      </button>
      {open && (
        <div
          ref={panelRef}
          id={panelId}
          className="settings-panel"
          role="dialog"
          aria-label="Settings"
          onKeyDown={(e) => {
            if (e.key === 'Escape') {
              e.stopPropagation()
              close()
            }
          }}
        >
          <Group label="Theme">
            {THEMES.map((t) => (
              <Choice key={t} active={theme === t} onClick={() => onTheme(t)} icon={THEME_ICON[t]}>
                {THEME_LABEL[t]}
              </Choice>
            ))}
          </Group>

          <Group label="Panes" note={noGlass ? glassNote : undefined}>
            {SURFACES.map((v) => (
              <Choice
                key={v}
                active={noGlass ? v === 'solid' : surface === v}
                disabled={noGlass}
                onClick={() => onSurface(v)}
                icon={v === 'glass' ? <GlassPanes /> : <SolidPane />}
              >
                {v === 'glass' ? 'Frosted' : 'Solid'}
              </Choice>
            ))}
          </Group>

          <Group label="Row density">
            {DENSITIES.map((d) => (
              <Choice key={d} active={density === d} onClick={() => onDensity(d)}>
                {d[0].toUpperCase() + d.slice(1)}
              </Choice>
            ))}
          </Group>

          <button
            type="button"
            className="settings-link"
            onClick={() => {
              setOpen(false)
              onShortcuts()
            }}
          >
            <KeyboardIcon />
            Keyboard shortcuts
            <kbd>?</kbd>
          </button>
        </div>
      )}
    </div>
  )
}

function Group({ label, note, children }: { label: string; note?: string; children: ReactNode }) {
  const id = useId()
  return (
    <div className="settings-group">
      <span id={id} className="settings-label">
        {label}
      </span>
      <div className="settings-seg" role="group" aria-labelledby={id}>
        {children}
      </div>
      {note && <p className="settings-note">{note}</p>}
    </div>
  )
}

function Choice({
  active,
  disabled,
  onClick,
  icon,
  children,
}: {
  active: boolean
  disabled?: boolean
  onClick: () => void
  icon?: ReactNode
  children: ReactNode
}) {
  return (
    <button
      type="button"
      className={`settings-choice${active ? ' is-active' : ''}`}
      aria-pressed={active}
      disabled={disabled}
      onClick={onClick}
    >
      {icon}
      {children}
    </button>
  )
}
