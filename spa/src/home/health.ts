import type { Health } from '../api/client.ts'

export function plural(n: number, one: string, many: string): string {
  return `${n.toLocaleString()} ${n === 1 ? one : many}`
}

/** One line per kind of trouble, worst first; empty when the window was clean. */
export function upstreamLines(u: Health['upstream']): string[] {
  const lines: string[] = []
  if (u.writeUnknown > 0) {
    lines.push(`${plural(u.writeUnknown, 'write', 'writes')} with an unknown outcome (ALM answered 5xx; it may have saved)`)
  }
  if (u.readFailed > 0) lines.push(`${plural(u.readFailed, 'read', 'reads')} that failed after every retry`)
  if (u.read5xx > 0) lines.push(`${plural(u.read5xx, 'server error', 'server errors')} on reads`)
  if (u.sessionsDropped > 0) lines.push(`${plural(u.sessionsDropped, 'expired session', 'expired sessions')} replaced`)
  return lines
}
