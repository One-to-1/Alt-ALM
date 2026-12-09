import type { BaselineState, LibraryPart } from '../api/client.ts'
import type { StatusTone } from '../detail/statusTone.ts'

/** A baseline's capture state in words; the badge colour only reinforces them. */
const STATE: Record<BaselineState, { label: string; tone: StatusTone }> = {
  CAPTURED: { label: 'Captured', tone: 'pass' },
  FAILED: { label: 'Capture failed', tone: 'fail' },
  CAPTURING: { label: 'Capturing', tone: 'info' },
  NOT_CAPTURED: { label: 'Not captured', tone: 'neutral' },
}

export function stateLabel(state: BaselineState | null): { label: string; tone: StatusTone } {
  return state ? STATE[state] : { label: 'Unknown', tone: 'neutral' }
}

/** What a part points at, in words: "Test Plan folder “Regression” (#1045)". */
export function partRoot(p: LibraryPart): string {
  const id = p.rootId ? `#${p.rootId}` : 'no root'
  if (!p.recognised) return `${p.table ?? 'Unknown table'} ${id}`
  return p.rootName ? `${p.kind} “${p.rootName}” (${id})` : `${p.kind} ${id}`
}
