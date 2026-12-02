/**
 * The Master Plan (P3, #144): a release's window as a timeline, one bar per cycle, a tick at each month and a
 * marker for today. Computed entirely client-side from `start-date`/`end-date` — there is nothing to fetch.
 *
 * ⚠️ Milestones cannot be drawn: REST has no read surface for them (AlmCollections write-only), so a timeline
 * that showed "no milestones" would be wrong. The caption says so.
 *
 * Presentation only: the cycle table beside it carries the same data as text, so the picture is `aria-hidden`
 * except for its one-line summary.
 */
export interface TimelineCycle {
  id: string
  name: string
  start: string
  end: string
}

const DAY = 86_400_000
/** Below this share of the track a bar's name goes beside it, not inside. */
const NARROW = 18

function day(s: string): number | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(s)
  return m ? Date.UTC(+m[1], +m[2] - 1, +m[3]) : null
}

export function ReleaseTimeline({
  start,
  end,
  cycles,
  today = new Date().toISOString().slice(0, 10),
}: {
  start: string
  end: string
  cycles: TimelineCycle[]
  /** Injected for tests; `yyyy-MM-dd`. */
  today?: string
}) {
  const s = day(start)
  const e = day(end)
  if (s === null || e === null || e < s) return null
  // A one-day release still needs width: the window is inclusive, so it spans (end - start + 1) days.
  const span = e - s + DAY
  const pct = (t: number) => `${(((t - s) / span) * 100).toFixed(3)}%`

  const ticks: { at: number; label: string }[] = []
  const first = new Date(s)
  for (let m = new Date(Date.UTC(first.getUTCFullYear(), first.getUTCMonth() + 1, 1)); m.getTime() <= e; ) {
    ticks.push({ at: m.getTime(), label: m.toLocaleString(undefined, { month: 'short', timeZone: 'UTC' }) })
    m = new Date(Date.UTC(m.getUTCFullYear(), m.getUTCMonth() + 1, 1))
  }
  const t = day(today)
  const showToday = t !== null && t >= s && t <= e

  const drawn = cycles
    .map((c) => ({ ...c, s: day(c.start), e: day(c.end) }))
    .filter((c): c is TimelineCycle & { s: number; e: number } => c.s !== null && c.e !== null)

  return (
    <figure className="timeline">
      <figcaption className="run-note">
        Master plan: {start} to {end}, {drawn.length} {drawn.length === 1 ? 'cycle' : 'cycles'}
        {showToday ? `, today is inside the release` : ''}. Milestones cannot be read over REST, so they are not drawn.
      </figcaption>
      <div className="timeline-track" aria-hidden="true">
        <div className="timeline-axis">
          {ticks.map((k) => (
            <span key={k.at} className="timeline-tick" style={{ left: pct(k.at) }}>
              {k.label}
            </span>
          ))}
        </div>
        {drawn.map((c) => {
          const left = ((Math.max(c.s, s) - s) / span) * 100
          const width = ((Math.min(c.e, e) - Math.max(c.s, s) + DAY) / span) * 100
          // A bar too narrow for its name carries it just outside, on a solid chip — never bare on the dots.
          const outside = width < NARROW
          return (
            <div key={c.id} className="timeline-lane">
              <div
                className="timeline-bar"
                style={{ left: `${left.toFixed(3)}%`, width: `${width.toFixed(3)}%` }}
                title={`${c.name}: ${c.start} to ${c.end}`}
              >
                {!outside && <span className="timeline-label">{c.name}</span>}
              </div>
              {outside && (
                <span className="timeline-label timeline-label-out" style={{ left: `calc(${(left + width).toFixed(3)}% + 4px)` }}>
                  {c.name}
                </span>
              )}
            </div>
          )
        })}
        {showToday && <div className="timeline-today" style={{ left: pct(t!) }} title={`Today, ${today}`} />}
      </div>
    </figure>
  )
}
