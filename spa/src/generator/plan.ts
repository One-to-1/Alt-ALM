import type { GenerationCounts, GenerationDensity, GenerationPlan, Project } from '../api/client.ts'

/** What the form edits. Turned into a `GenerationPlan` by the panel, which adds the project. */
export interface PlanDraft {
  /** Empty for "let the server assign one". Kept as text: a 64-bit seed does not fit a JS number. */
  seed: string
  counts: Required<GenerationCounts>
  density: Required<GenerationDensity>
  testSubtypeId: string
  containerTypeId: string
  /** Comma-separated; empty means the server's default (severity, priority). */
  defectLookupFields: string
  /** P5: formatted memos, and design steps that name their test's parameters as tokens. */
  richText: boolean
  /** P6: with rich text, a defect's picture is an attachment its description points at, not inline. */
  attachedImages: boolean
}

/**
 * A plan of roughly 50–60 rows that touches every entity P4a writes: a test folder with tests,
 * steps and parameters, a two-level requirement tree, one release with cycles and a milestone, and
 * defects — joined by coverage, traces, step-parameters and defect links.
 */
export const DEFAULT_DRAFT: PlanDraft = {
  seed: '',
  counts: {
    testFolders: 1,
    testsPerFolder: 4,
    requirements: 2,
    requirementDepth: 2,
    requirementFanout: 2,
    releaseFolders: 1,
    releasesPerFolder: 1,
    cyclesPerRelease: 2,
    milestonesPerRelease: 1,
    designStepsPerTest: 2,
    parametersPerTest: 2,
    defects: 3,
    // P4b: off by default, so a default plan creates exactly what it did before the Test Lab branch existed.
    testSetFolders: 0,
    testSetsPerFolder: 0,
    instancesPerSet: 0,
    runsPerInstance: 0,
  },
  density: {
    coveragePerRequirement: 0.6,
    tracesPerRequirement: 0.3,
    stepParameterDensity: 0.5,
    defectLinkDensity: 0.5,
  },
  testSubtypeId: 'MANUAL',
  containerTypeId: '',
  defectLookupFields: '',
  richText: false,
  attachedImages: false,
}

/** The form's draft as the plan the BFF takes. */
export function toPlan(project: Project, draft: PlanDraft): GenerationPlan {
  const lookups = draft.defectLookupFields
    .split(',')
    .map((s) => s.trim())
    .filter((s) => s !== '')
  return {
    domain: project.domain,
    project: project.project,
    seed: draft.seed.trim() === '' ? null : draft.seed.trim(),
    counts: { ...draft.counts },
    density: { ...draft.density },
    options: {
      testSubtypeId: draft.testSubtypeId.trim() || null,
      dateAnchor: null,
      containerTypeId: draft.containerTypeId.trim() || null,
      defectLookupFields: lookups.length > 0 ? lookups : null,
      richText: draft.richText,
      attachedImages: draft.richText && draft.attachedImages,
    },
  }
}

