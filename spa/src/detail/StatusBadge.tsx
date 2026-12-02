/**
 * An ALM run/instance status, always in words; the colour only reinforces it (alt-alm-ui: status colour is never
 * the only signal). Passed / Failed / Blocked get the success / danger / warning badge, anything else is neutral.
 */
export function StatusBadge({ status }: { status: string }) {
  const tone =
    status === 'Passed' ? 'badge-yes' : status === 'Failed' ? 'badge-error' : status === 'Blocked' ? 'badge-ro' : ''
  return <span className={`badge ${tone}`}>{status || 'No status'}</span>
}
