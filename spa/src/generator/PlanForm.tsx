import type { GenerationCounts, GenerationDensity } from '../api/client.ts'
import type { PlanDraft } from './plan.ts'
import { InfoTip } from '../shell/InfoTip.tsx'

const COUNT_FIELDS: { key: keyof GenerationCounts; label: string; group: string; max?: number }[] = [
  { key: 'testFolders', label: 'Test folders', group: 'Test plan' },
  { key: 'testsPerFolder', label: 'Tests per folder', group: 'Test plan' },
  { key: 'designStepsPerTest', label: 'Design steps per test', group: 'Test plan' },
  { key: 'parametersPerTest', label: 'Parameters per test', group: 'Test plan' },
  { key: 'requirements', label: 'Top-level requirements', group: 'Requirements' },
  { key: 'requirementDepth', label: 'Tree depth', group: 'Requirements' },
  { key: 'requirementFanout', label: 'Children per requirement', group: 'Requirements' },
  { key: 'releaseFolders', label: 'Release folders', group: 'Releases' },
  { key: 'releasesPerFolder', label: 'Releases per folder', group: 'Releases' },
  { key: 'cyclesPerRelease', label: 'Cycles per release', group: 'Releases' },
  { key: 'milestonesPerRelease', label: 'Milestones per release', group: 'Releases' },
  { key: 'defects', label: 'Defects', group: 'Defects' },
  { key: 'testSetFolders', label: 'Test set folders', group: 'Test Lab' },
  { key: 'testSetsPerFolder', label: 'Test sets per folder', group: 'Test Lab' },
  { key: 'instancesPerSet', label: 'Tests in each set', group: 'Test Lab' },
  // At most one: every status write on an instance creates another run (probe 49), so a second run could not
  // be told apart from the first when a halted run resumes. The server refuses more; the input says so first.
  { key: 'runsPerInstance', label: 'Runs per instance (0 or 1)', group: 'Test Lab', max: 1 },
]

const DENSITY_FIELDS: { key: keyof GenerationDensity; label: string }[] = [
  { key: 'coveragePerRequirement', label: 'Coverage per leaf requirement' },
  { key: 'tracesPerRequirement', label: 'Traces per requirement' },
  { key: 'stepParameterDensity', label: 'Step-parameters per (parameter, step)' },
  { key: 'defectLinkDensity', label: 'Links per defect' },
]

interface Props {
  draft: PlanDraft
  onChange: (next: PlanDraft) => void
  disabled?: boolean
}

/**
 * The plan's knobs. Validation is the server's ({@code GeneratorGate.checkPlan}): a plan that cannot
 * be generated comes back as a refusal or a preview problem naming why, so the form does not keep a
 * second, drifting copy of those rules — it only keeps inputs numeric and in range.
 */
export function PlanForm({ draft, onChange, disabled }: Props) {
  const groups = [...new Set(COUNT_FIELDS.map((f) => f.group))]
  return (
    <form className="gen-form" onSubmit={(e) => e.preventDefault()} aria-label="Generation plan">
      {groups.map((group) => (
        <fieldset key={group} className="gen-fieldset" disabled={disabled}>
          <legend>{group}</legend>
          {COUNT_FIELDS.filter((f) => f.group === group).map((f) => (
            <label key={f.key} className="gen-field">
              <span>{f.label}</span>
              <input
                className="field"
                type="number"
                min={0}
                max={f.max}
                step={1}
                value={draft.counts[f.key]}
                onChange={(e) => {
                  const n = Math.max(0, Math.trunc(Number(e.target.value) || 0))
                  onChange({ ...draft, counts: { ...draft.counts, [f.key]: f.max === undefined ? n : Math.min(f.max, n) } })
                }}
              />
            </label>
          ))}
        </fieldset>
      ))}

      <fieldset className="gen-fieldset" disabled={disabled}>
        <legend>
          Densities (0–1){' '}
          <InfoTip label="densities">
            How much linking the run creates between the records it makes, from 0 (none of that kind) upward.
            Higher values create more coverage, traces, step parameters or defect links.
          </InfoTip>
        </legend>
        {DENSITY_FIELDS.map((f) => (
          <label key={f.key} className="gen-field">
            <span>{f.label}</span>
            <input
              className="field"
              type="number"
              min={0}
              max={1}
              step={0.05}
              value={draft.density[f.key]}
              onChange={(e) =>
                onChange({
                  ...draft,
                  density: {
                    ...draft.density,
                    [f.key]: Math.min(1, Math.max(0, Number(e.target.value) || 0)),
                  },
                })
              }
            />
          </label>
        ))}
      </fieldset>

      <fieldset className="gen-fieldset" disabled={disabled}>
        <legend>Options</legend>
        <label className="gen-field" htmlFor="gen-seed">
          <span>
            Seed (empty = assign one){' '}
            <InfoTip label="the seed">
              The same seed with the same plan produces the same records, so a run can be repeated exactly. Leave
              it empty to get a new one; Preview shows the seed it used.
            </InfoTip>
          </span>
          <input
            id="gen-seed"
            className="field"
            inputMode="numeric"
            value={draft.seed}
            onChange={(e) => onChange({ ...draft, seed: e.target.value.replace(/[^0-9-]/g, '') })}
          />
        </label>
        <label className="gen-field">
          <span>Test subtype</span>
          <input
            className="field"
            value={draft.testSubtypeId}
            onChange={(e) => onChange({ ...draft, testSubtypeId: e.target.value })}
          />
        </label>
        <label className="gen-field">
          <span>Requirement container subtype (empty = default)</span>
          <input
            className="field"
            value={draft.containerTypeId}
            onChange={(e) => onChange({ ...draft, containerTypeId: e.target.value })}
          />
        </label>
        <label className="gen-field">
          <span>Defect lookup fields (comma-separated, empty = default)</span>
          <input
            className="field"
            value={draft.defectLookupFields}
            onChange={(e) => onChange({ ...draft, defectLookupFields: e.target.value })}
          />
        </label>
        <label className="gen-field gen-check">
          <input
            type="checkbox"
            checked={draft.richText}
            onChange={(e) => onChange({ ...draft, richText: e.target.checked })}
          />
          <span>Rich text: formatted memos, and steps that use their test's parameters</span>
          <InfoTip label="rich text">
            Design steps, expected results and defect descriptions get bold, italic and underlined phrases, a
            numbered list and a small table. Each step names its own test's parameters as {'<<<name>>>'} tokens,
            which ALM binds to the parameters the generator creates first.
          </InfoTip>
        </label>
        <label className="gen-field gen-check">
          <input
            type="checkbox"
            checked={draft.richText && draft.attachedImages}
            disabled={!draft.richText}
            onChange={(e) => onChange({ ...draft, attachedImages: e.target.checked })}
          />
          <span>Attach each defect&apos;s picture instead of embedding it</span>
          <InfoTip label="attached pictures">
            Off: the picture is part of the description itself. On: each defect is created first, its picture is
            filed as an attachment, and the description is updated to show it - one more row per defect. Needs rich
            text. The pictures go with their defects when a run is cleaned up.
          </InfoTip>
        </label>
      </fieldset>
    </form>
  )
}
