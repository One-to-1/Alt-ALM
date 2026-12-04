/**
 * Theme choice: light, dark, or follow the OS.
 *
 * "system" is a real third state, not a synonym for one of the other two — it stamps no attribute
 * at all and lets `prefers-color-scheme` decide, so a user who changes their OS at sunset sees the
 * app follow without touching a control.
 */

export const THEMES = ['system', 'light', 'dark'] as const
export type Theme = (typeof THEMES)[number]

const KEY = 'alt-alm.theme'

export function readTheme(): Theme {
  try {
    const raw = window.localStorage.getItem(KEY)
    return THEMES.includes(raw as Theme) ? (raw as Theme) : 'system'
  } catch {
    return 'system'
  }
}

export function applyTheme(theme: Theme): void {
  const root = document.documentElement
  if (theme === 'system') {
    root.removeAttribute('data-theme')
  } else {
    root.setAttribute('data-theme', theme)
  }
  try {
    window.localStorage.setItem(KEY, theme)
  } catch {
    // Preference just will not persist.
  }
}

/** What the user would actually see right now — needed to label a toggle honestly. */
export function effectiveTheme(theme: Theme): 'light' | 'dark' {
  if (theme !== 'system') return theme
  try {
    return window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
  } catch {
    return 'light'
  }
}

/**
 * Surface style (P7a): frosted glass, or solid panes. Two states. Glass is the default; "solid"
 * stamps `data-glass="off"` on the root, and index.css redefines only the glass ROLE tokens there.
 * The OS's reduced-transparency setting forces solid in CSS whatever is stored here, and the switch
 * says so rather than pretending to work.
 */
export const SURFACES = ['glass', 'solid'] as const
export type Surface = (typeof SURFACES)[number]

const SURFACE_KEY = 'alt-alm.surface'

export function readSurface(): Surface {
  try {
    return window.localStorage.getItem(SURFACE_KEY) === 'solid' ? 'solid' : 'glass'
  } catch {
    return 'glass'
  }
}

export function applySurface(surface: Surface): void {
  const root = document.documentElement
  if (surface === 'solid') {
    root.setAttribute('data-glass', 'off')
  } else {
    root.removeAttribute('data-glass')
  }
  try {
    window.localStorage.setItem(SURFACE_KEY, surface)
  } catch {
    // Preference just will not persist.
  }
}

/** True when the OS asks for reduced transparency, or the browser cannot blur: glass is off either way. */
export function glassUnavailable(): boolean {
  try {
    if (window.matchMedia('(prefers-reduced-transparency: reduce)').matches) return true
    if (typeof CSS !== 'undefined' && typeof CSS.supports === 'function') {
      return !(CSS.supports('backdrop-filter', 'blur(1px)') || CSS.supports('-webkit-backdrop-filter', 'blur(1px)'))
    }
    return false
  } catch {
    return false
  }
}
