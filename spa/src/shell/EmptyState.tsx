import './EmptyState.css'

/**
 * The one panel-level empty state: a contour mark, a title, a hint, and optional actions, over the
 * dot-grid canvas that fades out behind the message (index.css, "texture"). Every pane that can be
 * empty uses this, so "nothing here" looks the same everywhere. Errors are NOT empty states and keep
 * their own treatment: a failure must not look like a quiet, normal absence.
 */
export function EmptyState({
  title,
  children,
  role,
  size = 'pane',
}: {
  title: React.ReactNode
  children?: React.ReactNode
  role?: 'status'
  /** `pane` fills the space it is given; `inline` sits inside a tab panel's flow. */
  size?: 'pane' | 'inline'
}) {
  return (
    <div className={`empty-state empty-state-${size}`} role={role}>
      <div className="empty-state-body">
        <ContourMark />
        <p className="empty-state-title">{title}</p>
        {children}
      </div>
    </div>
  )
}

/** Topographic rings: decorative, so hidden from assistive technology. */
function ContourMark() {
  return (
    <svg className="empty-state-mark" viewBox="0 0 64 48" width="64" height="48" aria-hidden="true" focusable="false">
      <path d="M8 26C8 12 22 6 34 8c14 2 24 8 22 20-2 12-16 16-28 14C16 40 8 36 8 26Z" />
      <path d="M15 26c0-10 10-14 19-12 10 2 16 6 15 14-1 8-11 10-20 9-9-1-14-4-14-11Z" />
      <path d="M22 26c0-6 6-8 12-7s9 4 8 9c-1 4-6 5-12 5-5-1-8-3-8-7Z" />
      <path d="M29 26c0-3 3-4 5-3s3 3 2 5c-1 2-4 2-5 1-1.5-.5-2-1.5-2-3Z" />
    </svg>
  )
}
