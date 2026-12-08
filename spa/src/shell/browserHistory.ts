/**
 * The browser's Back and Forward, kept in step with the app's own Back stack (critique 2026-12-04: the browser's Back
 * left Alt-ALM altogether, because every move only REPLACED the address).
 *
 * The app's stack stays the authority - it holds what an address cannot (a folder scope, a group drill-in, a drill-in
 * scope). The browser gets one entry per step on that stack, each stamped with its depth, and a pop is read by comparing
 * the depth it lands on with the stack:
 *
 * - **below the stack, still this project's**: pop that many steps off the app's stack;
 * - **at the stack's own depth**: the same step - a panel was opened over it, or the address was changed under it - so
 *   the address is applied as it stands;
 * - **above the stack** (Forward): the app keeps no forward stack, so the address is applied and the current place is
 *   pushed, keeping the depths aligned;
 * - **below the base** - an entry from before a project switch or a reload: only the address survives, so it is
 *   applied, project included, and the stack starts again from there.
 */

const DEPTH = 'altalmDepth'
const PANEL = 'altalmPanel'

type Stamp = Record<string, unknown>

function stamp(state: unknown): Stamp {
  return state !== null && typeof state === 'object' ? (state as Stamp) : {}
}

/** The depth an entry was stamped with; an entry the app never stamped (the first load) is depth 0. */
export function entryDepth(state: unknown): number {
  const depth = stamp(state)[DEPTH]
  return typeof depth === 'number' && Number.isInteger(depth) && depth >= 0 ? depth : 0
}

/** True for the entry pushed when a panel opened, which Back can pop without leaving the app. */
export function isPanelEntry(state: unknown): boolean {
  return stamp(state)[PANEL] === true
}

/** Adds an entry at the current address; the address effect then rewrites it to wherever the app moves. */
export function pushEntry(depth: number, panel = false): void {
  try {
    window.history.pushState({ ...stamp(window.history.state), [DEPTH]: depth, [PANEL]: panel }, '', window.location.href)
  } catch {
    // A browser that refuses history entries keeps the in-app Back, which never depended on them.
  }
}

/** Re-marks the current entry as an ordinary step: a panel was left for a module, not closed. */
export function unmarkPanel(): void {
  try {
    const state = stamp(window.history.state)
    if (state[PANEL] === true) window.history.replaceState({ ...state, [PANEL]: false }, '', window.location.href)
  } catch {
    // As above.
  }
}

export type PopPlan =
  /** Take `steps` points off the app's stack and restore the last one taken. */
  | { kind: 'pop'; steps: number }
  /**
   * Apply the address. `pad` current places are pushed first (Forward past the stack); `reset` means the entry predates
   * the stack (a project switch or a reload), which then starts again with the entry as its base.
   */
  | { kind: 'address'; pad: number; reset: boolean }

export function planPop(targetDepth: number, base: number, stackLength: number): PopPlan {
  const relative = targetDepth - base
  if (relative < 0) return { kind: 'address', pad: 0, reset: true }
  if (relative < stackLength) return { kind: 'pop', steps: stackLength - relative }
  return { kind: 'address', pad: relative - stackLength, reset: false }
}
