import { statusTone, TONE_CLASS } from './statusTone.ts'

/**
 * An ALM status, always in words; the colour only reinforces it (alt-alm-ui: status colour is never the only signal).
 * The same badge in the detail pane and in the grids (statusTone.ts has the vocabulary).
 */
export function StatusBadge({ status }: { status: string }) {
  const tone = status ? TONE_CLASS[statusTone(status)] : ''
  return <span className={`badge badge-status ${tone}`.trimEnd()}>{status || 'No status'}</span>
}
