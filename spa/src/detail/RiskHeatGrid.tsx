import type { RiskAnalysis, RiskRow } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'

type Grid = NonNullable<RiskAnalysis['policyGrid']>

/**
 * The project's testing policy as a heat grid: risk down, functional complexity across, each cell the
 * testing level the policy assigns. Shading is ONE hue, darker = more testing (the level's position in
 * ALM's list), and every cell also states its level in words — colour is never the only signal. Each
 * cell counts the analyzed requirements that fall in it and their hours, so the grid doubles as the
 * analysis's distribution. A requirement using its own custom level still counts in its (risk, complexity)
 * cell — that is where it sits — but is marked "custom", so its hours are not read as the policy's.
 * A cell whose level the project's list lacks says so rather than guessing.
 */
export function RiskHeatGrid({ grid, rows }: { grid: Grid; rows: RiskRow[] }) {
  const analyzed = rows.filter((r) => r.status === 'ANALYZED')
  const steps = 4
  const shade = (label: string | null): number => {
    const i = label === null ? -1 : grid.levels.indexOf(label)
    if (i < 0 || grid.levels.length < 2) return -1
    // First level (most testing) is the darkest step; the last is the lightest.
    return Math.round(((grid.levels.length - 1 - i) / (grid.levels.length - 1)) * (steps - 1))
  }

  return (
    <div className="risk-heat">
      <table className="risk-heat-table">
        <caption>
          Testing policy{' '}
          <InfoTip label="testing policy">
            The testing level this project’s policy gives each combination of Risk and Functional Complexity. Darker
            means more testing. The figures in a cell are the requirements in this analysis that fall in it and
            their testing time.
          </InfoTip>
        </caption>
        <thead>
          <tr>
            <th scope="col" className="risk-heat-corner">
              <span>Risk</span> \ <span>Complexity</span>
            </th>
            {grid.complexity.map((c) => (
              <th key={c} scope="col">
                {c}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {grid.risk.map((risk, ri) => (
            <tr key={risk}>
              <th scope="row">{risk}</th>
              {grid.complexity.map((fc, ci) => {
                const level = grid.testingLevel[ri]?.[ci] ?? null
                const here = analyzed.filter((r) => r.risk === risk && r.functionalComplexity === fc)
                const hours = here.reduce((sum, r) => sum + (r.testingHours ?? 0), 0)
                const custom = here.filter((r) => r.custom).length
                const s = shade(level)
                const summary =
                  `Risk ${risk}, complexity ${fc}: ${level ?? 'level not in this project’s list'}` +
                  (here.length > 0 ? ` — ${here.length} ${here.length === 1 ? 'requirement' : 'requirements'}, ${hours} h` : '') +
                  (custom > 0 ? `; ${custom} of them ${custom === 1 ? 'uses its' : 'use their'} own custom level instead` : '')
                return (
                  <td key={fc} className={`risk-heat-cell${s >= 0 ? ` heat-${s}` : ''}`} title={summary}>
                    <span className="risk-heat-level">{level ?? '?'}</span>
                    <span className={`risk-heat-count${here.length === 0 ? ' is-zero' : ''}`}>
                      {here.length === 0 ? '—' : `${here.length} · ${hours} h`}
                    </span>
                    {custom > 0 && <span className="risk-heat-custom">{custom} custom</span>}
                  </td>
                )
              })}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
