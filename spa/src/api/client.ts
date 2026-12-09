// Typed client for the Alt-ALM BFF. Mirrors the BFF's grid + project contract
// (see docs/plan/architecture.md and the alt-alm-ui skill). No ALM schema is
// hardcoded here — columns and their types arrive from the metadata-driven
// /api/grid/{collection} response at runtime.

/** Exactly the 8 ALM field types. There is deliberately no boolean type. */
export type FieldType =
  | 'STRING'
  | 'MEMO'
  | 'NUMBER'
  | 'DATE'
  | 'DATE_TIME'
  | 'LOOKUP_LIST'
  | 'USERS_LIST'
  | 'REFERENCE'

export interface Project {
  domain: string
  project: string
  writable: boolean
}

export interface GridColumn {
  name: string
  label: string
  type: FieldType
  listId: number
  multiValue: boolean
  /**
   * ALM's own Details form would probably render this field (`active && visibleInWebUI`).
   *
   * ⚠️ An approximation, not a derivation — ALM does not expose its form layout over any documented
   * API. Probe 21 checked it against the stock client for a real record: right count, 16 of 17
   * names, wrong in both directions. Good enough to choose a default field set; not something to
   * treat as authoritative.
   */
  onDetailsForm: boolean
  /** ALM's built-in Risk Analysis group (`active && !visibleInWebUI`) — 25 fields in every project probed. */
  riskGroup: boolean
  /**
   * ALM's own Groupable flag.
   *
   * The Group-by control offers exactly these fields rather than guessing from the type, so a
   * project that made a field ungroupable stops seeing it offered instead of seeing it offered and
   * getting an error on click.
   */
  groupable: boolean
  /**
   * Whether an editor may offer this field at all.
   *
   * ⚠️ Derived server-side from `virtual` ALONE, and that narrowness is the point. `required` and
   * `editable` are deliberately not in this contract: probe 9 found a field reported as neither,
   * which ALM nonetheless demands on create. A form that trusted them would grey out a field the
   * server requires, so the flags are withheld rather than shipped with a warning nobody reads.
   */
  writable: boolean
  /**
   * Which mechanism supplies this field's values: `LIST`, `ENTITY`, `SUBTYPE` or `NONE`.
   *
   * ⚠️ **Branch on this, never on `type`.** "A field with choices" is three unrelated routes and the
   * field type cannot tell them apart: `type-id` and `target-rel` are both `REFERENCE`, but the
   * first resolves through the subtype endpoint and the second by querying the `release`
   * collection. Anything but `NONE` means the field has choices — fetch them with `fetchChoices`.
   */
  choiceSource: 'LIST' | 'ENTITY' | 'SUBTYPE' | 'NONE'
}

export interface GridRow {
  id: string
  /** Field name -> values. Always an array on the wire, even for single-value fields. */
  values: Record<string, string[]>
  childCount: number
  /** Non-null when this individual row failed to load/parse fully; UNVERIFIED shape, don't pattern-match the text. */
  error: string | null
}

export interface GridPage {
  rowsReturned: number
  /**
   * NOT a collection count — describes the page only (e.g. reads 0 when
   * pageSize=0 for a non-empty collection). Never render this as "N results".
   */
  reportedTotal: number
  mayHaveMore: boolean
}

export interface GridResponse {
  collection: string
  writable: boolean
  columns: GridColumn[]
  rows: GridRow[]
  page: GridPage
}

export interface GridQuery {
  collection: string
  /** "<domain>/<project>" */
  project: string
  pageSize: number
  /** 1-based. */
  start: number
  sort?: string
  desc?: boolean
  /** Field name -> literal value, ANDed. Rejected server-side if the field is unknown for this project. */
  filters?: Record<string, string>
}

/** One node of an ALM folder tree. */
export interface TreeNode {
  id: string
  name: string
  parentId: string | null
  hasChildren: boolean
}

/** A tree's root, or the reason it could not be resolved for this project. */
export interface TreeRoot {
  collection: string
  root: TreeNode | null
  error: string | null
}

export interface TreeChildren {
  collection: string
  /** The parents actually queried, after the server dropped blanks and duplicates. */
  parentIds: string[]
  nodes: TreeNode[]
  /** False when a page hit the 2,000-row cap, so `hasChildren` fell back to optimistic. */
  exact: boolean
}

/** A tree node carrying its full field values — hierarchy and columns in one payload. */
export interface TreeRow {
  id: string
  parentId: string
  hasChildren: boolean
  values: Record<string, string[]>
  error: string | null
  /**
   * Absent/null for a node of the tree's own collection; otherwise the collection of a LEAF filed in a folder - a
   * test set in Test Lab's folder tree. ⚠️ Ids are per collection: a test set and a folder can share one.
   */
  collection?: string | null
}

/** A level of tree rows plus this project's columns. */
export interface TreeRows {
  collection: string
  writable: boolean
  columns: GridColumn[]
  parentIds: string[]
  nodes: TreeRow[]
  exact: boolean
}

/** One server-side group-by bucket. `size` here IS a real count, unlike GridPage.reportedTotal. */
export interface GroupBucket {
  value: string
  label: string
  size: number
  /** ALM's own filter expression. ⚠️ Already quoted, and blank on a nested empty group — drill with `drill`. */
  expression: string
  /** The filter value selecting exactly this group at its level: the value, or `""` for an empty one (probe 47). */
  drill: string
  /** The next level's groups, when grouped by more than one field (#157). Empty at the last level. */
  children: GroupBucket[]
}

type ErrorKind =
  | 'access-denied'
  | 'bad-request'
  | 'alm-unavailable'
  | 'network'
  | 'unknown'
  // The record generator's own answers (P4a S8): a run already holds the one job slot or exists, and
  // a run id the server has no manifest for.
  | 'run-in-progress'
  | 'not-found'

/** Thrown by every client function. `retryable` distinguishes a transient 502 from a definitive 400/403. */
export class ApiError extends Error {
  readonly kind: ErrorKind
  readonly retryable: boolean
  readonly status: number | null
  readonly detail: string | undefined
  readonly almStatus: number | undefined
  /** The generator's refusal code (`PLAN_CHANGED`, `EXECUTE_DISABLED`, …) when the server sent one. */
  readonly code: string | undefined

  constructor(opts: {
    kind: ErrorKind
    message: string
    retryable: boolean
    status: number | null
    detail?: string
    almStatus?: number
    code?: string
  }) {
    super(opts.message)
    this.name = 'ApiError'
    this.kind = opts.kind
    this.retryable = opts.retryable
    this.status = opts.status
    this.detail = opts.detail
    this.almStatus = opts.almStatus
    this.code = opts.code
  }
}

interface AccessDeniedBody {
  error: 'access-denied'
  detail: string
}

interface BadRequestBody {
  error: 'bad-request'
  detail: string
}

interface AlmUnavailableBody {
  error: 'alm-unavailable'
  almStatus: number
}

/**
 * The BFF's `RequestOriginGuard` (plan D1) refused the request before any controller ran: it looked
 * like another website driving this browser (`cross-site-request`), or the server was reached by a
 * name it does not recognise (`unknown-host`). Definite — nothing was sent to ALM — so it is shown as
 * a refusal, never as "may not have been applied".
 */
interface RefusedRequestBody {
  error: 'cross-site-request' | 'unknown-host'
  detail: string
}

/** The generator's two answers that are neither a refusal of access nor a bad request (P4a S8). */
interface GeneratorStateBody {
  error: 'run-in-progress' | 'not-found'
  detail: string
}

type KnownErrorBody =
  | AccessDeniedBody
  | BadRequestBody
  | AlmUnavailableBody
  | RefusedRequestBody
  | GeneratorStateBody

function isKnownErrorBody(value: unknown): value is KnownErrorBody {
  if (typeof value !== 'object' || value === null || !('error' in value)) {
    return false
  }
  const kind = (value as { error: unknown }).error
  return (
    kind === 'access-denied' ||
    kind === 'bad-request' ||
    kind === 'alm-unavailable' ||
    kind === 'cross-site-request' ||
    kind === 'unknown-host' ||
    kind === 'run-in-progress' ||
    kind === 'not-found'
  )
}

/** The generator's refusal code, when the body carries one. */
function codeOf(body: unknown): string | undefined {
  if (typeof body === 'object' && body !== null && 'code' in body) {
    const c = (body as { code: unknown }).code
    return typeof c === 'string' ? c : undefined
  }
  return undefined
}

async function toApiError(response: Response): Promise<ApiError> {
  let body: unknown = null
  try {
    body = await response.json()
  } catch {
    // Non-JSON error body (e.g. a proxy/500 HTML page) — fall through to the generic case below.
  }

  if (isKnownErrorBody(body)) {
    switch (body.error) {
      case 'access-denied':
        return new ApiError({
          kind: 'access-denied',
          message: body.detail || 'Access to this project or collection was denied.',
          retryable: false,
          status: response.status,
          detail: body.detail,
          code: codeOf(body),
        })
      case 'bad-request':
        return new ApiError({
          kind: 'bad-request',
          message: body.detail || 'The request was invalid.',
          retryable: false,
          status: response.status,
          detail: body.detail,
          code: codeOf(body),
        })
      case 'alm-unavailable':
        return new ApiError({
          kind: 'alm-unavailable',
          message: `ALM did not respond correctly (upstream status ${body.almStatus}). This may be transient.`,
          retryable: true,
          status: response.status,
          almStatus: body.almStatus,
        })
      case 'cross-site-request':
      case 'unknown-host':
        return new ApiError({
          kind: 'access-denied',
          message: body.detail,
          retryable: false,
          status: response.status,
          detail: body.detail,
        })
      case 'run-in-progress':
      case 'not-found':
        return new ApiError({
          kind: body.error,
          message: body.detail,
          retryable: false,
          status: response.status,
          detail: body.detail,
          code: codeOf(body),
        })
    }
  }

  // An unrecognised error body may still carry a detail worth showing (the OTA sidecar's masked COM message).
  const detail =
    typeof body === 'object' && body !== null && typeof (body as { detail?: unknown }).detail === 'string'
      ? (body as { detail: string }).detail
      : undefined
  return new ApiError({
    kind: 'unknown',
    message: `Request failed with status ${response.status}.`,
    retryable: response.status >= 500,
    status: response.status,
    detail,
  })
}

async function apiGet<T>(path: string): Promise<T> {
  let response: Response
  try {
    response = await fetch(path, { headers: { Accept: 'application/json' } })
  } catch {
    throw new ApiError({
      kind: 'network',
      message: 'Could not reach the server. Check your connection and try again.',
      retryable: true,
      status: null,
    })
  }

  if (!response.ok) {
    throw await toApiError(response)
  }

  return (await response.json()) as T
}

export function fetchProjects(): Promise<Project[]> {
  return apiGet<Project[]>('/api/projects')
}

export function fetchGrid(query: GridQuery): Promise<GridResponse> {
  const params = new URLSearchParams({
    project: query.project,
    pageSize: String(query.pageSize),
    start: String(query.start),
  })
  if (query.sort) {
    params.set('sort', query.sort)
  }
  if (query.desc !== undefined) {
    params.set('desc', String(query.desc))
  }
  // Repeated `filter=field:value`. Only the first colon splits server-side, so values may
  // contain colons; field names cannot.
  for (const [field, value] of Object.entries(query.filters ?? {})) {
    if (value.trim() !== '') {
      params.append('filter', `${field}:${value}`)
    }
  }

  return apiGet<GridResponse>(`/api/grid/${encodeURIComponent(query.collection)}?${params.toString()}`)
}

/** Every tree's root for this project. Unused modules report an error rather than failing the call. */
export function fetchTreeRoots(project: string): Promise<TreeRoot[]> {
  return apiGet<TreeRoot[]>(`/api/tree/roots?project=${encodeURIComponent(project)}`)
}

/**
 * Children of one or more folders.
 *
 * Pass a whole level's ids to get it in one request. The server needs the batch anyway to answer
 * `hasChildren` exactly — ALM's own `children-count` is always 0 (probe 19) — so asking node by
 * node costs more requests *and* yields a worse answer.
 */
export function fetchTreeChildren(
  project: string,
  collection: string,
  parentIds: string | string[],
): Promise<TreeChildren> {
  const params = new URLSearchParams({ project })
  for (const id of Array.isArray(parentIds) ? parentIds : [parentIds]) {
    params.append('parentId', id)
  }
  return apiGet<TreeChildren>(
    `/api/tree/${encodeURIComponent(collection)}/children?${params.toString()}`,
  )
}

/**
 * One or more tree levels WITH field values and columns — the tree-grid's read.
 *
 * Same batching as fetchTreeChildren; this variant drops the id/name/parent-id projection so the
 * table beside the tree column has something to render.
 */
export function fetchTreeRows(
  project: string,
  collection: string,
  parentIds: string | string[],
): Promise<TreeRows> {
  const params = new URLSearchParams({ project })
  for (const id of Array.isArray(parentIds) ? parentIds : [parentIds]) {
    params.append('parentId', id)
  }
  return apiGet<TreeRows>(
    `/api/tree/${encodeURIComponent(collection)}/rows?${params.toString()}`,
  )
}

/** One entity by id. Throws ApiError with status 404 when it does not exist in this project. */
export function fetchDetail(
  project: string,
  collection: string,
  id: string,
): Promise<GridResponse> {
  const params = new URLSearchParams({ project })
  return apiGet<GridResponse>(
    `/api/detail/${encodeURIComponent(collection)}/${encodeURIComponent(id)}?${params.toString()}`,
  )
}

/**
 * One related-entity tab — Attachments, Linked Defects, Requirement Traceability…
 *
 * The set is derived from ALM's own `customization/entities/{e}/relations/` per project, never
 * hardcoded: requirement has 22 relations, test 27, defect 17, and the labels are per-project
 * customization.
 */
/**
 * One grid within a tab.
 *
 * ALM's Requirement Traceability tab holds two — "Trace From (Requirements that affect X)" and
 * "Trace To (Requirements affected by X)" — under a single heading, which is why a tab is a list of
 * tables rather than a single grid.
 */
export interface RelatedTable {
  key: string
  label: string
  /** The entity a row reaches — what following it opens. */
  targetEntity: string
  /** The module to open, or '' when this build has none for that entity. */
  targetCollection: string
  /**
   * The column on the related collection holding the open record's id.
   *
   * This is what turns "all test instances" into "this test set's instances", and it comes from the
   * relation's own storage descriptor rather than from anything this file knows — `cycle-id` is
   * right for a test instance in the probed project and is not a promise about the next one.
   */
  scopeField: string
  /** Further clauses independent of the open record, e.g. a polymorphic join's discriminator. */
  scopeFixed: Record<string, string>
  /**
   * Whether rows carry a far-end id at all.
   *
   * False for a plain-reference relation, which names only the column pointing back at the open
   * record. Those rows can be listed but not followed.
   */
  navigable: boolean
  /**
   * How to create a row in this table, or null when it takes no new links.
   *
   * Null for almost everything, and each null is a real reason rather than a missing feature:
   * attachments are files, containment tables are not links, and a table whose far entity has no
   * module here has no way to pick a target. See the BFF's `TabDto.Link`.
   */
  link: RelatedLink | null
}

/**
 * The write shape of one link, as the server derived it from relation metadata.
 *
 * ⚠️ Deliberately opaque to this file. The SPA never assembles these field names — it posts a
 * target id to a route naming a tab and a table, and the server rebuilds the shape from the same
 * metadata it sent here. Naming `requirement-id`/`test-id` in the client would be asserting that
 * every ALM project stores coverage the way the probed one does.
 */
export interface RelatedLink {
  /** The collection a link row lives in — needed to DELETE one, which is how unlinking works. */
  collection: string
  ownerField: string
  targetField: string
  fixed: Record<string, string>
}

/**
 * Whether this table can be opened as a full grid.
 *
 * ⚠️ Computed here rather than read off the wire. The server has the same predicate
 * (`TabDto.Table.scopable()`), but Jackson serialises a record's *components*, and that is a method
 * — so it never arrives. Keep the two in step: without a scope column there is no filter that
 * selects these rows, and opening a grid anyway would draw the entire collection under a heading
 * naming one record.
 */
export function isScopable(table: RelatedTable): boolean {
  return table.scopeField !== '' && table.targetCollection !== ''
}

export interface RelatedTab {
  /** Stable id for requesting this tab's rows. Derived from entities, not the label. */
  key: string
  label: string
  /** The collection the rows come from, so the UI can say where they are from. */
  collection: string
  /** Attachments render differently — they are files, not records. */
  attachment: boolean
  tables: RelatedTable[]
  /** The ALM relation names merged into this tab; shown when a tab's contents look surprising. */
  relations: string[]
}

/** Where following a related row leads. */
export interface LinkTarget {
  entity: string
  collection: string
  id: string
  /**
   * The far record's own name — ALM's "Defect: Summary" / "Req: Name" column.
   *
   * ⚠️ Resolved by the server with a second read, because it is NOT in the link row. From a
   * requirement's Linked Defects tab, `second-endpoint-name` on the join row names *the requirement
   * you are already looking at*, so rendering the join's own name column would show the wrong
   * record's name and look entirely plausible. Empty when the lookup failed.
   */
  name: string
}

export interface RelatedTableRows {
  tabKey: string
  tableKey: string
  label: string
  grid: GridResponse
  /** Row id → its far end. Absent for rows whose relation names no far-end column. */
  targets: Record<string, LinkTarget>
}

/**
 * The ancestor chain of a node, root first, ending with the node.
 *
 * ALM has no "ancestors of" query, so the BFF walks parent-id upward. `truncated` means the walk
 * stopped early (a dangling parent or a pathological depth) and the tree can select but not fully
 * expand to the node.
 */
export interface TreePath {
  collection: string
  id: string
  ids: string[]
  truncated: boolean
}

/** The ancestors a tree must expand to reveal one record. 404 when the id is not in this project. */
export function fetchTreePath(
  project: string,
  collection: string,
  id: string,
  /** The record's own collection when it is a LEAF filed in this tree (a test set in Test Lab), not a folder. */
  leaf?: string,
): Promise<TreePath> {
  const params = new URLSearchParams({ project })
  if (leaf) params.set('leaf', leaf)
  return apiGet<TreePath>(
    `/api/tree/${encodeURIComponent(collection)}/path/${encodeURIComponent(id)}?${params.toString()}`,
  )
}

export interface TabStrip {
  collection: string
  tabs: RelatedTab[]
  /**
   * Candidate relations that did NOT become tabs, each with the rule that discarded it.
   *
   * Worth surfacing rather than dropping on the floor: ALM shows a "Business Models Linkage" tab
   * and we cannot, because `bpm-links` 404s (probe 23). Without this the absence is inexplicable.
   */
  dropped: Record<string, string>
}

/** Which related-entity tabs this collection has in this project. Metadata only — reads no records. */
export function fetchTabs(project: string, collection: string): Promise<TabStrip> {
  const params = new URLSearchParams({ project })
  return apiGet<TabStrip>(
    `/api/tabs/${encodeURIComponent(collection)}?${params.toString()}`,
  )
}

/**
 * The tables behind one tab, for one record.
 *
 * Each table's rows come back shaped as a grid, so the same column/row rendering works. Throws
 * ApiError 404 when the tab key is not one this entity has — a real answer, since the strip is
 * per-project.
 */
export function fetchTabRows(
  project: string,
  collection: string,
  id: string,
  tabKey: string,
): Promise<RelatedTableRows[]> {
  const params = new URLSearchParams({ project })
  return apiGet<RelatedTableRows[]>(
    `/api/tabs/${encodeURIComponent(collection)}/${encodeURIComponent(id)}/` +
      `${encodeURIComponent(tabKey)}?${params.toString()}`,
  )
}

/**
 * Which of a record's related tabs hold rows — what colours the tab rail.
 *
 * ⚠️ A tab **missing from the map is unknown, not empty**: the server leaves out any tab whose probe
 * failed, because "empty" and "we could not tell" look identical to a reader and only one is true.
 * Render a missing key as unmarked, never as a hollow dot.
 */
export function fetchTabsPopulated(
  project: string,
  collection: string,
  id: string,
): Promise<Record<string, boolean>> {
  const params = new URLSearchParams({ project })
  return apiGet<Record<string, boolean>>(
    `/api/tabs/${encodeURIComponent(collection)}/${encodeURIComponent(id)}?${params.toString()}`,
  )
}

/** One recorded change to a record: which field, and what it went from and to. */
export interface HistoryChange {
  field: string
  label: string
  oldValue: string
  newValue: string
}

/** One change event. `changes` may be empty — ALM records some events without recording what altered. */
export interface HistoryEntry {
  id: string
  action: string
  /** `yyyy-MM-dd HH:mm:ss` as ALM sent it. No timezone offset, so it is NOT parsed into a Date. */
  time: string
  user: string
  changes: HistoryChange[]
}

export interface History {
  collection: string
  id: string
  /** Newest first. */
  entries: HistoryEntry[]
  /**
   * Always true so far, and the reason an empty list must never render as "nothing happened".
   *
   * Probe 24 read 678 audit entries across 119 records of a live project: every one an `UPDATE`,
   * spanning 12 fields, none of them a memo. Creates and rich-text edits leave no trace at all.
   */
  partial: boolean
}

/** A record's change history — the History tab's Audit Log. */
/** One of ALM's own public favorites (saved grid views) for a module - P6, #117/#160. Read-only. */
export interface AlmFavorite {
  id: string
  name: string
  filters: Record<string, string>
  sort: string
  desc: boolean
  columns: string[]
  /** Filter fields the BFF will not send: an ALM expression the grid's one-literal route would change. */
  unsentFilters?: string[]
}

/** What "Save as ALM favorite" sends: the grid's view as it stands. */
export interface FavoriteDraft {
  name: string
  filters: Record<string, string>
  sort: string
  desc: boolean
  columns: string[]
}

/**
 * Saves the grid's view as a new PUBLIC ALM favorite (P6, probe 57). Requirements and defects only - the BFF refuses
 * a grid whose ALM module number is unverified. An `unknown` outcome may have saved it: never resend blind.
 */
export function saveFavorite(project: string, collection: string, draft: FavoriteDraft): Promise<WriteResult> {
  return apiWrite(`/api/records/${encodeURIComponent(collection)}/favorites` + projectQuery(project), 'POST', draft)
}

export function fetchFavorites(project: string, collection: string): Promise<AlmFavorite[]> {
  const params = new URLSearchParams({ project })
  return apiGet<AlmFavorite[]>(`/api/favorites/${encodeURIComponent(collection)}?${params.toString()}`)
}

/** P6 #177: the three version-control operations ALM's REST reference documents. */
export type VcOperation = 'check-out' | 'check-in' | 'undo-check-out'

/**
 * Checks a version-controlled record out or in, or undoes its check-out. A check-in always makes a NEW version
 * (the BFF never sends OverrideLastVersion true). An unknown outcome is verified by re-reading `vc-status`.
 */
export function versionControl(
  project: string,
  collection: string,
  id: string,
  op: VcOperation,
  comment?: string,
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}/versions/${op}` + projectQuery(project),
    'POST',
    { comment: comment ?? '' },
  )
}

/** One version of a record in a version-controlled project (P6, #174). Strings as ALM sends them. */
export interface RecordVersion {
  number: string
  date: string
  time: string
  user: string
  comments: string
  status: string
}

/** A record's versions, newest first. Only for a record that carries a `vc-status` - ALM 500s elsewhere. */
export function fetchVersions(project: string, collection: string, id: string): Promise<RecordVersion[]> {
  const params = new URLSearchParams({ project })
  return apiGet<RecordVersion[]>(
    `/api/versions/${encodeURIComponent(collection)}/${encodeURIComponent(id)}?${params.toString()}`,
  )
}

export function fetchHistory(
  project: string,
  collection: string,
  id: string,
): Promise<History> {
  const params = new URLSearchParams({ project })
  return apiGet<History>(
    `/api/history/${encodeURIComponent(collection)}/${encodeURIComponent(id)}?${params.toString()}`,
  )
}

/**
 * What stands between the user and a module.
 *
 * Three kinds of "no", kept apart because they are different promises: `BUILDABLE` will arrive,
 * `NEEDS_SIDECAR` needs a Windows deployment, `NO_API` is a permanent property of the product.
 */
export type ModuleReach = 'READABLE' | 'BUILDABLE' | 'NEEDS_SIDECAR' | 'NO_API'

export interface ModuleItem {
  key: string
  label: string
  /** The collection to open, or '' when there is nothing to open. */
  collection: string
  reach: ModuleReach
  /** One sentence naming the evidence. Empty when READABLE. */
  reason: string
}

export interface ModuleGroup {
  /** ALM's own grouping. Empty for an ungrouped entry. */
  name: string
  items: ModuleItem[]
}

export interface ModuleRail {
  groups: ModuleGroup[]
}

/**
 * ALM's navigation rail with a reachability verdict per entry.
 *
 * Not project-scoped: the rail is ALM's product structure, and the verdicts describe this build's
 * capabilities rather than any project's data.
 */
export function fetchModules(): Promise<ModuleRail> {
  return apiGet<ModuleRail>('/api/modules')
}

/** One permitted value. `value` is what a write sends — for a reference that is an **id**. */
export interface Choice {
  value: string
  label: string
}

/**
 * Every field's permitted values for a collection, in one request.
 *
 * Keyed by field name. ⚠️ A field with no choices is **absent from the map**, covering both "there
 * are none" and "they could not be read" — both mean *do not constrain this field*. Rendering an
 * empty dropdown for either makes the field impossible to fill.
 *
 * One call rather than one per field: a requirement has 27 lookup fields plus 3 references, so
 * per-field fetching would cost 30 requests to open one editor.
 */
export function fetchChoices(
  project: string,
  collection: string,
): Promise<Record<string, Choice[]>> {
  return apiGet<Record<string, Choice[]>>(
    `/api/choices/${encodeURIComponent(collection)}?project=${encodeURIComponent(project)}`,
  )
}

/** One lookup list: a display name and the values ALM permits. */
export interface LookupList {
  name: string
  values: string[]
}

/**
 * Every lookup list in a project, keyed by list id as a string.
 *
 * ⚠️ **List ids are instance-specific** (ADR 0005) — a list id means nothing outside the project it
 * came from, so this must be re-fetched on a project switch and never cached across one. Resolve a
 * column's `listId` against it rather than assuming any id is stable.
 *
 * A list with an EMPTY `values` is a real answer, not a missing one: three of the sandbox's 39 have
 * no items, and a field bound to one permits nothing. Treat empty as "no choices", never as
 * "unbound, so free text".
 */
/**
 * ⚠️ Not used by the record editor — that uses {@link fetchChoices}, which covers all three
 * mechanisms. This stays for bulk work (rendering lookup labels across a whole grid) where one
 * request beats one per field. Do not resolve an editor's dropdown from here: two code paths for
 * the same values is how they drift apart.
 */
export function fetchLists(project: string): Promise<Record<string, LookupList>> {
  return apiGet<Record<string, LookupList>>(`/api/lists?project=${encodeURIComponent(project)}`)
}

/**
 * A related record the grid can be filtered by (#155): `<alias>.<field>` names a field of the record at
 * the other end. Only aliases ALM marks unique are listed, since it answers an ambiguous one with a 500.
 */
export interface CrossFilter {
  alias: string
  /** The relation's own label; may be blank. */
  label: string
  targetEntity: string
  columns: GridColumn[]
}

/** The related records this collection's grid can be filtered by. Metadata only — reads no records. */
export function fetchCrossFilters(project: string, collection: string): Promise<CrossFilter[]> {
  const params = new URLSearchParams({ project })
  return apiGet<CrossFilter[]>(`/api/cross-filters/${encodeURIComponent(collection)}?${params.toString()}`)
}

/** Server-side group-by counts, nested over one to three fields (#157). */
export function fetchGroups(
  project: string,
  collection: string,
  fields: string[],
): Promise<GroupBucket[]> {
  const params = new URLSearchParams({ project })
  // Each name encoded on its own; the commas are structure (a semicolon would group by the first only).
  const spec = fields.map(encodeURIComponent).join(',')
  return apiGet<GroupBucket[]>(`/api/groups/${encodeURIComponent(collection)}/${spec}?${params.toString()}`)
}

// ============================================================================================
// Writes.
//
// ⚠️ The shape of this half is dictated by one fact: an ALM 5xx MAY HAVE COMMITTED THE ROW. So a
// write has three outcomes, not two, and the third one is not an error — it is an answer the user
// has to be shown. Modelling it as a thrown ApiError with `retryable: true` (the shape reads use)
// would be actively harmful here: it invites the automatic retry that turns one uncertain write
// into two records.
//
// Hence a discriminated union rather than a promise that resolves or throws. There is deliberately
// no `ok` boolean and no `success` field, for the same reason the BFF's AlmWriteResult has no
// isSuccess(): a convenience boolean is exactly how 'unknown' gets quietly bucketed with one of
// the other two.

/** One thing wrong with a write body, refused before it reached ALM. */
export interface WriteProblem {
  /** The field it concerns; empty for a whole-body problem. */
  field: string
  /** Stable machine-readable code — branch on this, never on `detail`. */
  code: string
  detail: string
}

export type WriteResult =
  /**
   * The server confirmed it.
   *
   * `detail` is the BFF's one-line account. Usually just "committed"; for an upload it is where a
   * rename is reported — ALM stores a second `a.txt` as `a1.txt` rather than refusing it (probe 40).
   */
  | { kind: 'committed'; id: string | null; retried: boolean; detail?: string }
  /**
   * ⚠️ ALM returned a server error and the row's fate is genuinely unknown.
   *
   * `verified: true` means a follow-up query found the record, so the caller can proceed — but this
   * is still not `committed`, because "the row exists" and "the write succeeded" are different
   * claims and only the first has evidence. `verified: false` means nobody knows: re-read before
   * retrying, because retrying blind is how duplicates get made.
   */
  | { kind: 'unknown'; id: string | null; verified: boolean; detail: string }
  /** ALM refused it outright. Nothing was written. */
  | { kind: 'rejected'; errorId: string; detail: string }
  /** Refused by the BFF's validation before ALM was contacted. Nothing was written. */
  | { kind: 'invalid'; problems: WriteProblem[] }
  /**
   * The record changed since it was read.
   *
   * ⚠️ A normal outcome of editing, not an exception — hence a union member the caller must handle
   * rather than a throw it can forget. Note this is *detection*: ALM has no optimistic locking, so
   * a write landing in the instant between the check and the request is still lost.
   */
  | { kind: 'conflict'; detail: string }

/** The wire shape of the BFF's write response. Not exported: callers get a `WriteResult`. */
interface WriteResponseBody {
  outcome: string
  id: string | null
  verified: boolean
  retried: boolean
  errorId: string
  detail: string
  problems: WriteProblem[]
}

function isWriteResponseBody(value: unknown): value is WriteResponseBody {
  return (
    typeof value === 'object' &&
    value !== null &&
    typeof (value as { outcome?: unknown }).outcome === 'string'
  )
}

function toWriteResult(body: WriteResponseBody): WriteResult {
  switch (body.outcome) {
    case 'COMMITTED':
      return { kind: 'committed', id: body.id, retried: body.retried, detail: body.detail }
    case 'UNKNOWN':
      return { kind: 'unknown', id: body.id, verified: body.verified, detail: body.detail }
    case 'REJECTED':
      return { kind: 'rejected', errorId: body.errorId, detail: body.detail }
    case 'INVALID':
      return { kind: 'invalid', problems: body.problems ?? [] }
    default:
      // An outcome this build does not know. Treated as unknown rather than as success: the safe
      // direction for an unrecognised write outcome is "go and look", never "it worked".
      return {
        kind: 'unknown',
        id: body.id,
        verified: false,
        detail: `The server reported an outcome this app does not recognise (${body.outcome}). Re-read the record before retrying.`,
      }
  }
}

async function apiWrite(
  path: string,
  method: 'POST' | 'PUT' | 'DELETE',
  body?: unknown,
): Promise<WriteResult> {
  let response: Response
  // A FormData body goes as-is, with NO Content-Type of ours: the browser has to write the
  // multipart boundary into that header itself, and setting it by hand would omit the boundary.
  const isForm = typeof FormData !== 'undefined' && body instanceof FormData
  try {
    response = await fetch(path, {
      method,
      headers:
        body === undefined || isForm
          ? { Accept: 'application/json' }
          : { Accept: 'application/json', 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : isForm ? (body as FormData) : JSON.stringify(body),
    })
  } catch {
    // ⚠️ A network failure on a WRITE is not the same as one on a read. The request may have
    // reached the server and committed before the connection dropped, so this is explicitly NOT
    // retryable — the one case where a fetch that never returned still means "go and look".
    throw new ApiError({
      kind: 'network',
      message:
        'The connection failed while saving. The change may or may not have been applied — re-read the record before trying again.',
      retryable: false,
      status: null,
    })
  }

  let parsed: unknown = null
  try {
    parsed = await response.json()
  } catch {
    // Non-JSON body; handled below.
  }

  // Too large for the BFF to accept. Refused while the request was parsed, so nothing reached ALM —
  // a definite "no", which the generic error path below would word as "may not have been applied".
  if (response.status === 413) {
    const detail =
      typeof parsed === 'object' && parsed !== null && 'detail' in parsed
        ? String((parsed as { detail: unknown }).detail)
        : 'The file is too large. Nothing was sent to ALM.'
    return { kind: 'rejected', errorId: 'too-large', detail }
  }

  // A version conflict has its own status and its own body shape.
  if (response.status === 409) {
    const detail =
      typeof parsed === 'object' && parsed !== null && 'detail' in parsed
        ? String((parsed as { detail: unknown }).detail)
        : 'The record changed since you opened it.'
    return { kind: 'conflict', detail }
  }

  // ⚠️ This branch must come BEFORE the generic !response.ok handling, and that ordering is the
  // whole point. The BFF serves an unresolved UNKNOWN as 502; a 502 falling through to the error
  // path would become `retryable: true` — an invitation to re-send a write that may already have
  // landed. Whenever the body carries a write outcome, the BODY is the authority, not the status.
  if (isWriteResponseBody(parsed)) {
    return toWriteResult(parsed)
  }

  if (!response.ok) {
    throw toApiErrorFrom(response, parsed)
  }

  throw new ApiError({
    kind: 'unknown',
    message: 'The server returned a response this app could not interpret.',
    retryable: false,
    status: response.status,
  })
}

/** `toApiError` for a body already consumed — a Response body can only be read once. */
function toApiErrorFrom(response: Response, body: unknown): ApiError {
  if (isKnownErrorBody(body)) {
    switch (body.error) {
      case 'access-denied':
        return new ApiError({
          kind: 'access-denied',
          message: body.detail || 'Access to this project was denied.',
          retryable: false,
          status: response.status,
          detail: body.detail,
        })
      case 'bad-request':
        return new ApiError({
          kind: 'bad-request',
          message: body.detail || 'The request was invalid.',
          retryable: false,
          status: response.status,
          detail: body.detail,
        })
      case 'alm-unavailable':
        return new ApiError({
          kind: 'alm-unavailable',
          message: `ALM did not respond correctly (upstream status ${body.almStatus}).`,
          // Not retryable, unlike the read path's handling of the same body: this is a write.
          retryable: false,
          status: response.status,
          almStatus: body.almStatus,
        })
      case 'cross-site-request':
      case 'unknown-host':
        return new ApiError({
          kind: 'access-denied',
          message: body.detail,
          retryable: false,
          status: response.status,
          detail: body.detail,
        })
      case 'run-in-progress':
      case 'not-found':
        return new ApiError({
          kind: body.error,
          message: body.detail,
          retryable: false,
          status: response.status,
          detail: body.detail,
          code: codeOf(body),
        })
    }
  }
  return new ApiError({
    kind: 'unknown',
    message: `The save failed with status ${response.status}. The change may not have been applied — re-read the record.`,
    retryable: false,
    status: response.status,
  })
}

function projectQuery(project: string): string {
  return `?project=${encodeURIComponent(project)}`
}

/**
 * Where to point a link so an attachment downloads.
 *
 * ⚠️ **A plain URL, not a fetch.** The BFF answers with `Content-Disposition: attachment`, so an
 * ordinary `<a href>` is the whole implementation — the browser saves the file, shows its own
 * progress, and streams it without Alt-ALM ever holding the bytes in memory. Fetching into a blob
 * and synthesising a click would buy nothing and would break on anything large.
 *
 * ⚠️ **Every attachment downloads; there is no preview route and no `download` attribute here.**
 * Alt-ALM is one deployable on one origin (ADR 0001), so an attachment rendered inline runs with
 * the app's own session — an uploaded `.html` or `.svg` would be stored XSS rather than a preview.
 * The single rule lives in the BFF's response headers, where a caller cannot opt out of it; this
 * function only decides where to point.
 */
export function attachmentFileUrl(
  project: string,
  collection: string,
  entityId: string,
  attachmentId: string,
): string {
  return (
    `/api/attachments/${encodeURIComponent(collection)}/${encodeURIComponent(entityId)}` +
    `/${encodeURIComponent(attachmentId)}/file${projectQuery(project)}`
  )
}

/** One attachment filed against a record. No media type — see the BFF's `AttachmentDto`. */
export interface Attachment {
  id: string
  name: string
  description: string
  size: number
}

/**
 * The attachments filed against one record. Metadata only; no bytes are fetched.
 *
 * Used for two different things, and it is worth knowing both: the Attachments tab lists them, and
 * a memo needs the name→id map to point an embedded `<img>` at {@link attachmentImageUrl} — ALM
 * writes the image's *filename* into the memo's `src`, never its id.
 */
export async function fetchAttachments(
  project: string,
  collection: string,
  id: string,
): Promise<Attachment[]> {
  const body = await apiGet<{ items: Attachment[] }>(
    `/api/attachments/${encodeURIComponent(collection)}/${encodeURIComponent(id)}` +
      projectQuery(project),
  )
  return body.items ?? []
}

/**
 * Where to point an `<img src>` for an image whose bytes live in ALM.
 *
 * A separate route from {@link attachmentFileUrl}, deliberately: "this may render in the browser"
 * is then a property of the URL the page asked for rather than of a header somebody has to get
 * right. The BFF serves it inline only when the media type is a raster image **and** the bytes
 * start the way that format does — ALM derives its type from the file extension, so the claim on
 * its own is not evidence. Anything else answers 415 and the image does not appear.
 */
export function attachmentImageUrl(
  project: string,
  collection: string,
  entityId: string,
  attachmentId: string,
): string {
  return (
    `/api/attachments/${encodeURIComponent(collection)}/${encodeURIComponent(entityId)}` +
    `/${encodeURIComponent(attachmentId)}/image${projectQuery(project)}`
  )
}

/**
 * Attaches one file to a record.
 *
 * ⚠️ **The name may change, and `detail` says so.** ALM renames a duplicate rather than refusing it
 * (`a.txt` → `a1.txt`, probe 40), and the BFF replaces characters a multipart header cannot carry.
 * Show `detail` when it is not plain "attached".
 *
 * ⚠️ **Never offer "try again" on `unknown`.** A second upload is not a retry: ALM stores it as a new
 * file under a new name, so the obvious button would leave two copies.
 *
 * An empty file is refused by the BFF (ALM answers a 0-byte upload with a misleading 404) — that
 * arrives as a thrown `bad-request` ApiError, like any other request the BFF will not send.
 */
export function uploadAttachment(
  project: string,
  collection: string,
  id: string,
  file: File,
): Promise<WriteResult> {
  const form = new FormData()
  form.append('file', file, file.name)
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}/attachments` +
      projectQuery(project),
    'POST',
    form,
  )
}

/**
 * Files an image for a memo to embed (P5): uploaded as rich content (`ref-subtype=1`), and refused unless its
 * bytes are a PNG, JPEG or GIF. A committed result's `id` is the attachment's; {@link fetchMemoImageSrc} turns
 * it into the address the memo stores. ⚠️ The image is filed on the record at once, whether or not the memo
 * that would show it is ever saved.
 */
export function uploadMemoImage(project: string, collection: string, id: string, file: File): Promise<WriteResult> {
  const form = new FormData()
  form.append('file', file, file.name)
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}/memo-images` + projectQuery(project),
    'POST',
    form,
  )
}

/** The name ALM stored an attachment under, and the absolute ALM address a memo embeds it by (probe 37). */
export function fetchMemoImageSrc(
  project: string,
  collection: string,
  id: string,
  attachmentId: string,
): Promise<{ name: string; src: string }> {
  return apiGet(
    `/api/attachments/${encodeURIComponent(collection)}/${encodeURIComponent(id)}` +
      `/${encodeURIComponent(attachmentId)}/memo-src` +
      projectQuery(project),
  )
}

/**
 * Removes one attachment from a record, by the attachment's own id.
 *
 * Not {@link deleteRecord}: an attachment is a sub-resource of the record it is filed against, so its
 * address needs the owning record, and its id means nothing on its own.
 */
export function deleteAttachment(
  project: string,
  collection: string,
  id: string,
  attachmentId: string,
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}` +
      `/attachments/${encodeURIComponent(attachmentId)}${projectQuery(project)}`,
    'DELETE',
  )
}

/**
 * Adds a parameter to a test. Plain text throughout — the BFF escapes the two memo fields and sends
 * the `ref-count` ALM silently requires (probe 9).
 *
 * ⚠️ A name already on the test, compared **case-insensitively**, comes back `rejected` with ALM's
 * own message (`Duplicate Test Parameter: '…'`). ALM answers it with a 500 that stores nothing
 * (probe 41), so the BFF reports a refusal rather than an unknown.
 *
 * Editing one is {@link editTestParameter}; removing one is {@link deleteRecord} on
 * `test-parameters`, like any row with an id.
 */
export function addTestParameter(
  project: string,
  testId: string,
  parameter: { name: string; description?: string; defaultValue?: string },
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/tests/${encodeURIComponent(testId)}/parameters${projectQuery(project)}`,
    'POST',
    parameter,
  )
}

/**
 * Edits a test's parameter in place. Plain text, like {@link addTestParameter}; a member left out is
 * unchanged, and an empty description or default value clears it.
 *
 * `expectedValues` is the row as READ — the raw stored values (a memo's HTML), not the plain text
 * the form showed — because the BFF compares it with what ALM holds now. A rename onto a name the
 * test already has comes back `rejected`: ALM's 500 for it changes nothing (probe 41).
 */
export function editTestParameter(
  project: string,
  testId: string,
  parameterId: string,
  edit: { name?: string; description?: string; defaultValue?: string },
  expectedValues: Record<string, FieldValue>,
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/tests/${encodeURIComponent(testId)}/parameters/${encodeURIComponent(parameterId)}` +
      projectQuery(project),
    'PUT',
    { ...edit, expectedValues },
  )
}

/**
 * A field's value on the wire: a string, or an array of strings for a multi-value field.
 *
 * ⚠️ The model has exactly two multi-value fields, `target-rel` and `target-rcyc`, both References.
 * The array spelling is what probe 33 verified ALM accepts — one entry per value. A plain string
 * stays a plain string for every other field, so the common case reads as it always did.
 */
export type FieldValue = string | string[]

/**
 * Starts a manual run of a test instance: ALM synthesizes a run (`Fast_Run_…`) with its steps copied from the
 * design steps. On success `id` is the NEW RUN's id. ⚠️ Every call creates another run (probe 49) — set the
 * verdict afterwards with `updateRecord(project, 'runs', runId, { status })`, never by calling this again.
 */
export function startRun(project: string, instanceId: string): Promise<WriteResult> {
  return apiWrite(
    `/api/records/test-instances/${encodeURIComponent(instanceId)}/runs${projectQuery(project)}`,
    'POST',
    {},
  )
}

/** Adds one test to a test set as a new test instance; the BFF derives the instance type from the test's. */
export function addTestToSet(project: string, testSetId: string, testId: string): Promise<WriteResult> {
  return apiWrite(
    `/api/records/test-sets/${encodeURIComponent(testSetId)}/instances${projectQuery(project)}`,
    'POST',
    { testId },
  )
}

/** What a duplicate did: the copy's own create, its name, and the children copied with it (a test's). */
export interface DuplicateResult {
  /** The copy's create - the outcome that matters. ⚠️ `unknown` may still have made the copy: never offer a retry. */
  result: WriteResult
  name: string
  parametersCopied: number
  parametersFailed: number
  stepsCopied: number
  stepsFailed: number
}

/**
 * Duplicates one record beside the original, as ALM's Copy/Paste does (user, 2026-12-04): "{name} (copy)" in the same
 * folder, plus a test's parameters and design steps. Requirements, tests, test sets and defects.
 */
export async function duplicateRecord(project: string, collection: string, id: string): Promise<DuplicateResult> {
  let response: Response
  try {
    response = await fetch(
      `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}/duplicate${projectQuery(project)}`,
      { method: 'POST', headers: { Accept: 'application/json' } },
    )
  } catch {
    // A write: the copy may have been made before the connection dropped. Not retryable - go and look.
    throw new ApiError({
      kind: 'network',
      message: 'The connection failed while copying. A copy may or may not have been made - reload the list first.',
      retryable: false,
      status: null,
    })
  }
  let parsed: unknown = null
  try {
    parsed = await response.json()
  } catch {
    // handled below
  }
  const body = parsed as Partial<DuplicateResult> & { record?: unknown }
  // As in apiWrite: whenever the body carries the copy's outcome, the BODY decides, not the status (502 = unknown).
  if (body && isWriteResponseBody(body.record)) {
    return {
      result: toWriteResult(body.record),
      name: String(body.name ?? ''),
      parametersCopied: Number(body.parametersCopied ?? 0),
      parametersFailed: Number(body.parametersFailed ?? 0),
      stepsCopied: Number(body.stepsCopied ?? 0),
      stepsFailed: Number(body.stepsFailed ?? 0),
    }
  }
  if (!response.ok) throw toApiErrorFrom(response, parsed)
  throw new ApiError({
    kind: 'unknown',
    message: 'The server returned a response this app could not interpret.',
    retryable: false,
    status: response.status,
  })
}

/** Creates one record. `fields` is logical field name → value; order is irrelevant. */
export function createRecord(
  project: string,
  collection: string,
  fields: Record<string, FieldValue>,
): Promise<WriteResult> {
  return apiWrite(`/api/records/${encodeURIComponent(collection)}${projectQuery(project)}`, 'POST', {
    fields,
  })
}

/**
 * Updates one record.
 *
 * ⚠️ Fields omitted from `fields` are left alone, but a field that IS present is replaced outright.
 * For a comment field that means every earlier comment is destroyed — use {@link addComment}, which
 * exists precisely because this function would do that and report success.
 *
 * @param expectedValues what this edit was based on, for the fields it is changing. Omitting it
 *   is "I accept overwriting a concurrent edit", not "there is no concurrency".
 *   ⚠️ NOT a `ver-stamp`. A stamp also moves when someone files a child under the record, so
 *   guarding on one refused saves where no field the user touched had changed (probe 34). Baselines
 *   for fields absent from `fields` are ignored by the BFF rather than refused.
 */
export function updateRecord(
  project: string,
  collection: string,
  id: string,
  fields: Record<string, FieldValue>,
  expectedValues?: Record<string, FieldValue>,
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}${projectQuery(project)}`,
    'PUT',
    { fields, expectedValues: expectedValues ?? null },
  )
}

/**
 * Links this record to another one.
 *
 * The route names a **tab and a table**, never a link collection: the collection and both field
 * names are rebuilt server-side from the metadata that drew the tab, so the only links creatable
 * are the ones this client was shown. `tableKey` cannot default — ALM's Requirement Traceability
 * holds two tables and they write the same collection in opposite directions.
 *
 * ⚠️ ALM refuses a duplicate link with an HTTP **500** (probe 38, all three link collections). Our
 * rule maps a 5xx to `unknown` and then verifies, which finds the row that was already there and
 * reports it as present — harmless, since the link the user wanted exists, but it slightly
 * overclaims. Callers should not offer to link a record that is already linked.
 */
export function createLink(
  project: string,
  collection: string,
  id: string,
  tabKey: string,
  tableKey: string,
  targetId: string,
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}` +
      `/links/${encodeURIComponent(tabKey)}/${encodeURIComponent(tableKey)}` +
      projectQuery(project),
    'POST',
    { targetId },
  )
}

/** Deletes one record. ⚠️ No cascade: deleting a folder does not delete what is inside it. */
export function deleteRecord(
  project: string,
  collection: string,
  id: string,
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}${projectQuery(project)}`,
    'DELETE',
  )
}

/**
 * Adds a comment, preserving the ones already there. The merge happens server-side.
 *
 * @param expectedThread the comment field's value as this view rendered it. The concurrency
 *   baseline for a comment is the thread itself: it is the only thing a comment write can destroy,
 *   and it is what the reader was looking at.
 */
export function addComment(
  project: string,
  collection: string,
  id: string,
  comment: string,
  author?: string,
  expectedThread?: string,
): Promise<WriteResult> {
  return apiWrite(
    `/api/records/${encodeURIComponent(collection)}/${encodeURIComponent(id)}/comments${projectQuery(project)}`,
    'POST',
    { comment, author: author ?? null, expectedThread: expectedThread ?? null },
  )
}

/**
 * The comment field's name for a collection, or null when it has none.
 *
 * Discovered rather than assumed: a requirement's is `comments`, a defect's is `dev-comments`, and
 * neither tracks the physical column name. A null means do not offer a comment box at all.
 */
export async function fetchCommentField(
  project: string,
  collection: string,
): Promise<string | null> {
  try {
    const body = await apiGet<{ field: string }>(
      `/api/records/${encodeURIComponent(collection)}/comment-field${projectQuery(project)}`,
    )
    return body.field
  } catch (error) {
    if (error instanceof ApiError && error.status === 404) {
      return null
    }
    throw error
  }
}

// ==================================================================================================
// The record generator (P4a S8). Mirrors GeneratorDto on the BFF.
// ==================================================================================================

/** Which project a generator answer is about. `pseudonym` is what logs and manifests carry. */
export interface GeneratorTarget {
  domain: string
  project: string
  pseudonym: string
  sandbox: boolean
}

/** A refusal by code: branch on `code`, never on `detail`. */
export interface GeneratorRefusal {
  code: string
  detail: string
}

/**
 * Whether this project may be planned into and executed against — the generator's own gates. ⚠️ Not
 * `Project.writable`: the generator's targets are the enrolled projects (its own allowlist was removed
 * 2026-12-03), but its execute and non-sandbox switches are separate, stricter answers.
 */
export interface GeneratorConfig {
  target: GeneratorTarget
  plannable: boolean
  executable: boolean
  refusal: GeneratorRefusal | null
  prefix: string
  maxRowsPerRun: number
}

/** Every count is optional on the wire; the BFF defaults an absent one to what an older plan meant. */
export interface GenerationCounts {
  testFolders?: number
  testsPerFolder?: number
  requirements?: number
  requirementDepth?: number
  requirementFanout?: number
  releaseFolders?: number
  releasesPerFolder?: number
  cyclesPerRelease?: number
  milestonesPerRelease?: number
  designStepsPerTest?: number
  parametersPerTest?: number
  defects?: number
  /** P4b: test-set folders, sets per folder, and distinct generated tests placed in every set. */
  testSetFolders?: number
  testSetsPerFolder?: number
  instancesPerSet?: number
  /** P4b S2: 0 or 1 - a run started on every instance, with a verdict from the pass/fail mix. */
  runsPerInstance?: number
}

export interface GenerationDensity {
  coveragePerRequirement?: number
  tracesPerRequirement?: number
  stepParameterDensity?: number
  defectLinkDensity?: number
}

export interface GenerationOptions {
  testSubtypeId?: string | null
  /** `yyyy-MM-dd`; null until a preview stamps it. */
  dateAnchor?: string | null
  containerTypeId?: string | null
  defectLookupFields?: string[] | null
  /** P5: formatted memo text, with entity-encoded `<<<parameter>>>` tokens in design steps. Off by default. */
  richText?: boolean | null
  /** P6: attach each defect's picture instead of inlining it (needs `richText`). Off by default. */
  attachedImages?: boolean | null
}

export interface GenerationPlan {
  domain: string
  project: string
  /** A decimal 64-bit integer AS A STRING — a JS number would round it and the digest would change. */
  seed: string | null
  counts: GenerationCounts
  density: GenerationDensity
  options: GenerationOptions
}

export interface SampleField {
  field: string
  values: string[]
}

export interface RowProblem {
  nodeKey: string
  field: string
  code: string
  detail: string
}

export interface DryRunPreview {
  runId: string
  seed: string
  digest: string
  dateAnchor: string | null
  counts: Record<string, number>
  levels: string[][]
  /** collection -> its first row's fields, in the order the write sends them */
  samples: Record<string, SampleField[]>
  problems: RowProblem[]
  estimatedRequests: number
  unverified: string[]
}

export interface PreviewResponse {
  target: GeneratorTarget
  /** The plan as stamped (seed assigned, date anchored): send it back unchanged to start the run. */
  plan: GenerationPlan
  preview: DryRunPreview
}

export interface RunThroughput {
  rows: number
  requests: number
  p50Ms: number
  p95Ms: number
  rowsPerMinute: number
  verifiedUnknown: number
  retried: number
}

export type RunState = 'RUNNING' | 'HALTED' | 'FINISHED' | 'INTERRUPTED'

export interface RunHalt {
  key: string
  kind: string | null
  errorId: string
  detail: string
}

export interface RunProgress {
  runId: string
  state: RunState
  done: number
  total: number
  currentKey: string | null
  halt: RunHalt | null
  ids: Record<string, string>
  throughput: RunThroughput
}

export type CleanupMode = 'REPLAY' | 'SWEEP'

export interface CleanupItem {
  collection: string
  id: string
  label: string
  present: boolean
}

export interface CleanupResult {
  planned: number
  deleted: number
  alreadyAbsent: number
  stoppedAt: string | null
  refused: string[]
  complete: boolean
}

export interface CleanupResponse {
  target: GeneratorTarget
  runId: string
  source: string
  items: CleanupItem[]
  refused: string[]
  toDelete: number
  /** Echo as `previewedDigest` to execute exactly this preview. */
  digest: string
  result: CleanupResult | null
}

/**
 * A POST whose answer is an ordinary JSON document, not a record-write outcome — which is why it is
 * not `apiWrite`: a preview answers 200 with no `outcome`, and `apiWrite` would call that
 * uninterpretable.
 *
 * @param startsWork true when the request may already have changed ALM by the time the connection
 *                   drops (starting or resuming a run, executing a cleanup). A network failure is
 *                   then NOT retryable, exactly as for `apiWrite`: re-sending a start that landed
 *                   would be refused at best, and the run's own progress is the thing to look at.
 */
async function apiPost<T>(path: string, body: unknown, startsWork: boolean): Promise<T> {
  let response: Response
  try {
    response = await fetch(path, {
      method: 'POST',
      headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
    })
  } catch {
    throw new ApiError({
      kind: 'network',
      message: startsWork
        ? 'The connection failed after the request was sent. The run may have started — check its progress before trying again.'
        : 'Could not reach the server. Check your connection and try again.',
      retryable: !startsWork,
      status: null,
    })
  }
  if (!response.ok) {
    throw await toApiError(response)
  }
  return (await response.json()) as T
}

// ============================================================================================
// Risk-based testing (#17-19).

/** A requirement type's part in risk analysis (ALM's per-type `risk-analysis-type`). */
export type RiskKind = 'analysis' | 'assessment' | 'none'

/** Requirement type id → its risk kind, for this project. Metadata only. */
export function fetchRiskKinds(project: string): Promise<Record<string, RiskKind>> {
  return apiGet<Record<string, RiskKind>>(`/api/rbt/requirement-kinds${projectQuery(project)}`)
}

export interface RiskRow {
  id: string
  name: string
  status: 'ANALYZED' | 'EXCLUDED' | 'NOT_ASSESSED'
  risk: string | null
  functionalComplexity: string | null
  testingLevel: string | null
  /** Whole hours — what is written; ALM stores this field as an Integer (probe 48). */
  testingHours: number | null
  exactHours: number | null
  custom: boolean
  note: string | null
}

export interface RiskAnalysis {
  requirementId: string
  available: boolean
  /** Why there is no analysis: not an analysis type, own settings, no exported policy. */
  unavailableReason: string | null
  policySource: string | null
  timeUnits: string | null
  result: {
    rows: RiskRow[]
    analyzed: number
    excluded: number
    notAssessed: number
    requiredTestingHours: number
    requiredDevelopmentHours: number
  } | null
  /** The project's testing policy as labels: testingLevel[risk][complexity], in the lists' own order. */
  policyGrid: {
    risk: string[]
    complexity: string[]
    testingLevel: (string | null)[][]
    /** The testing-level list in ALM's order — first is the most testing. */
    levels: string[]
  } | null
}

export interface RiskApplied {
  analysis: RiskAnalysis
  writes: { id: string; outcome: string; detail: string | null }[]
}

/** "Analyze": what each assessment requirement below would get. Writes nothing. */
export function fetchRiskAnalysis(project: string, requirementId: string): Promise<RiskAnalysis> {
  return apiGet<RiskAnalysis>(
    `/api/rbt/requirements/${encodeURIComponent(requirementId)}/analysis${projectQuery(project)}`,
  )
}

/**
 * "Analyze and Apply to Children": the server recomputes from fresh reads (never from a preview sent back)
 * and writes each analyzed requirement's level, hours, date and "based on". One outcome per write.
 */
/** Analysis View (#124), read over REST (probe 61). */
export interface AnalysisFolder {
  id: string
  name: string | null
  parentId: string | null
  isPublic: boolean
  owner: string | null
  /** `hp.analysis.public` / `hp.analysis.private` are the browsable roots; other `hp.*` roots are ALM's own. */
  logicalName: string | null
}

export interface AnalysisItem {
  id: string
  name: string | null
  parentId: string | null
  /** `Graph`, `TemplateReport`, ... - ALM's own tokens. */
  type: string | null
  /** `SummaryGraph`, `ProgressGraph`, `TrendGraph`, `AgeGraph`, `TemplateBasedReport`, ... */
  subType: string | null
  /** The entity the item is about (`defect`, `requirement`, ...), or `UnspecifiedEntity`. */
  module: string | null
  isPublic: boolean
  owner: string | null
  lastModified: string | null
}

export interface AnalysisTree {
  folders: AnalysisFolder[]
  items: AnalysisItem[]
}

/** A graph's axes by ALM's PHYSICAL column names; `filtered` = the definition carries a filter. */
export interface GraphDefinition {
  xAxisField: string | null
  groupByField: string | null
  sumOfField: string | null
  filtered: boolean
}

export interface AnalysisDetail {
  item: AnalysisItem
  /** Memo HTML - render through the memo sanitiser, never raw. */
  description: string | null
  graph: GraphDefinition | null
}

/** A Summary graph drawn from ALM's own group-by counts; `buckets` nest by the group-by field. */
export interface AnalysisGraph {
  collection: string
  x: { name: string; label: string }
  groupBy: { name: string; label: string } | null
  /** The graph's own filter, applied by the server (probe 62) - shown with the chart, never hidden. */
  filters: { field: string; label: string; condition: string }[]
  buckets: GroupBucket[]
  /** How this differs from ALM's own rendering (an Age graph's grouping, probe 66), or null. Always shown. */
  note?: string | null
  /** `progress` / `trend` buckets are days (ISO dates) and draw as lines; the rest as bars. */
  kind?: 'summary' | 'age' | 'progress' | 'trend'
}

/** 422 `unsupported` (with the reason in `detail`) when the graph cannot be drawn faithfully. */
export function fetchAnalysisGraph(project: string, id: string): Promise<AnalysisGraph> {
  return apiGet<AnalysisGraph>(`/api/analysis/items/${encodeURIComponent(id)}/graph${projectQuery(project)}`)
}

export function fetchAnalysisTree(project: string): Promise<AnalysisTree> {
  return apiGet<AnalysisTree>(`/api/analysis/tree${projectQuery(project)}`)
}

export function fetchAnalysisItem(project: string, id: string): Promise<AnalysisDetail> {
  return apiGet<AnalysisDetail>(`/api/analysis/items/${encodeURIComponent(id)}${projectQuery(project)}`)
}

/** Business Models (probe 67): folders over REST, models over the OTA sidecar. Read-only. */
export interface BpmFolder {
  id: string
  name: string | null
  parentId: string | null
}

export interface BpmModel {
  id: string
  name: string | null
  parentId: string | null
  /** `BPMN` or `EPC`. */
  notation: string | null
  notationVersion: string | null
  author: string | null
  status: string | null
  priority: string | null
  activities: number | null
  paths: number | null
  subModel: boolean
  sourceFile: string | null
  importDate: string | null
  vendor: string | null
}

export interface BpmTree {
  folders: BpmFolder[]
  models: BpmModel[]
}

/**
 * One diagram element as ALM stored it. A node has x/y/width/height; a connector has points and its ends' GUIDs.
 * `type` is ALM's element type: `bpmn_activity_task`, `epc_event`, `bpmn_connector_sequenceflow`, ...
 */
export interface BpmElement {
  id: string | null
  guid: string | null
  name: string | null
  type: string | null
  subtype: string | null
  x: number | null
  y: number | null
  width: number | null
  height: number | null
  points: [number, number][]
  source: string | null
  target: string | null
  pool: string | null
  lane: string | null
  embeddedIn: string | null
  visible: string | null
  testable: string | null
  status: string | null
  requirementId: string | null
}

export interface BpmPath {
  id: string | null
  name: string | null
  activities: number | null
  status: string | null
  priority: string | null
  requirementId: string | null
}

export interface BpmModelDetail {
  model: BpmModel
  elements: BpmElement[]
  paths: BpmPath[]
}

/** 503 `needs-ota-sidecar` (reason in `detail`) where the server runs no sidecar. */
export function fetchBpmTree(project: string): Promise<BpmTree> {
  return apiGet<BpmTree>(`/api/business-models/tree${projectQuery(project)}`)
}

export function fetchBpmModel(project: string, id: string): Promise<BpmModelDetail> {
  return apiGet<BpmModelDetail>(`/api/business-models/${encodeURIComponent(id)}${projectQuery(project)}`)
}

/**
 * The ALM API key the server uses (P7c). Where it lives and when it last changed - never the key itself: anyone may
 * change it, nobody can read it (user, 2026-12-09).
 */
export interface KeyStatus {
  source: 'file' | 'properties'
  changedAt: string | null
}

export function fetchKeyStatus(): Promise<KeyStatus> {
  return apiGet<KeyStatus>('/api/admin/credentials')
}

/**
 * Tests a new key with ALM and, if ALM accepts it, makes it the server's key. 422 `key-refused` when ALM does not
 * accept it (nothing changes). Not retried on a dropped connection: the swap may already have happened.
 */
export function rotateKey(clientId: string, secret: string): Promise<{ status: string; changedAt: string }> {
  return apiPost('/api/admin/credentials', { clientId, secret }, true)
}

/** Libraries (P7d, probe 71), read through the OTA sidecar. */
export interface LibraryFolder {
  id: string | null
  name: string | null
  parentId: string | null
}

/** A library part: the root ALM copies into each baseline. `recognised` is false for a table this build does not know. */
export interface LibraryPart {
  id: string | null
  name: string | null
  table: string | null
  rootId: string | null
  kind: string | null
  collection: string | null
  rootName: string | null
  recognised: boolean
}

export type BaselineState = 'NOT_CAPTURED' | 'CAPTURING' | 'FAILED' | 'CAPTURED'

export interface LibraryBaseline {
  id: string | null
  name: string | null
  state: BaselineState | null
  repositoryCaptured: boolean
  description: string | null
  createdBy: string | null
  created: string | null
}

export interface Library {
  id: string | null
  name: string | null
  folderId: string | null
  description: string | null
  createdBy: string | null
  created: string | null
  parts: LibraryPart[]
  baselines: LibraryBaseline[]
}

export interface LibrariesView {
  folders: LibraryFolder[]
  libraries: Library[]
}

/** 503 `needs-ota-sidecar` (reason in `detail`) where the server runs no sidecar. */
export function fetchLibraries(project: string): Promise<LibrariesView> {
  return apiGet<LibrariesView>(`/api/libraries${projectQuery(project)}`)
}

/** Dashboard View (#125), read over REST (probe 65). Folders share the Analysis View's shape. */
export interface DashboardPage {
  id: string
  name: string | null
  title: string | null
  parentId: string | null
  isPublic: boolean
  owner: string | null
  lastModified: string | null
}

export interface DashboardTree {
  folders: AnalysisFolder[]
  pages: DashboardPage[]
}

/**
 * One cell of a page's grid, 0-based. `name`/`subType` are null when the analysis item it shows could not be read
 * (deleted, or someone's private item).
 */
export interface DashboardCell {
  id: string
  analysisItemId: string | null
  row: number
  column: number
  width: number
  height: number
  name: string | null
  subType: string | null
}

export interface DashboardPageDetail {
  page: DashboardPage
  /** Memo HTML - render through the memo sanitiser, never raw. */
  description: string | null
  cells: DashboardCell[]
}

export function fetchDashboardTree(project: string): Promise<DashboardTree> {
  return apiGet<DashboardTree>(`/api/analysis/dashboards/tree${projectQuery(project)}`)
}

export function fetchDashboardPage(project: string, id: string): Promise<DashboardPageDetail> {
  return apiGet<DashboardPageDetail>(
    `/api/analysis/dashboards/pages/${encodeURIComponent(id)}${projectQuery(project)}`,
  )
}

/** One match from ALM's Find Similar Defects (#108). Name/status are null when REST did not return the defect. */
export interface SimilarDefect {
  id: string
  name: string | null
  status: string | null
  severity: string | null
}

/** `total` counts every match; `items` the first 50, in ALM's order (it gives no score). */
export interface SimilarDefects {
  ratio: number
  total: number
  items: SimilarDefect[]
}

/**
 * #108 over the OTA sidecar (probe 59): defects similar to this one, itself excluded. `ratio` 1-100, higher is
 * stricter. 503 = no sidecar on this server.
 */
export function fetchSimilarDefects(project: string, defectId: string, ratio: number): Promise<SimilarDefects> {
  return apiGet<SimilarDefects>(
    `/api/similar-defects/${encodeURIComponent(defectId)}${projectQuery(project)}&ratio=${ratio}`,
  )
}

/** #108 before filing: defects whose summary or description is like this text (probe 59). */
export function fetchSimilarDefectsToText(project: string, text: string, ratio: number): Promise<SimilarDefects> {
  return apiGet<SimilarDefects>(
    `/api/similar-defects${projectQuery(project)}&ratio=${ratio}&text=${encodeURIComponent(text)}`,
  )
}

/**
 * ADR 0003: asks the BFF's OTA sidecar to re-read this project's risk policy from ALM (reads only, in ALM).
 * 503 = no sidecar on this server, 502 = OTA failed (the detail says why, masked).
 */
export function refreshRiskPolicy(project: string): Promise<unknown> {
  return apiPost<unknown>(`/api/rbt/policy/refresh${projectQuery(project)}`, {}, true)
}

export function applyRiskAnalysis(project: string, requirementId: string): Promise<RiskApplied> {
  return apiPost<RiskApplied>(
    `/api/records/requirements/${encodeURIComponent(requirementId)}/rbt-analysis${projectQuery(project)}`,
    {},
    true,
  )
}

function targetQuery(domain: string, project: string): string {
  return `domain=${encodeURIComponent(domain)}&project=${encodeURIComponent(project)}`
}

export function fetchGeneratorConfig(project: Project): Promise<GeneratorConfig> {
  return apiGet<GeneratorConfig>(`/api/generator/config?${targetQuery(project.domain, project.project)}`)
}

/** A dry run: resolves and validates the plan, writes nothing. */
export function previewGeneration(plan: GenerationPlan): Promise<PreviewResponse> {
  return apiPost<PreviewResponse>('/api/generator/preview', plan, false)
}

/**
 * Starts the run the preview showed. The server refuses (`PLAN_CHANGED`) unless the stamped plan,
 * the preview's run id and its digest all match what it would resolve now.
 */
export function startGeneration(
  plan: GenerationPlan,
  runId: string,
  previewedDigest: string,
): Promise<{ runId: string }> {
  return apiPost<{ runId: string }>('/api/generator/runs', { plan, runId, previewedDigest }, true)
}

export function fetchGenerationRun(runId: string): Promise<RunProgress> {
  return apiGet<RunProgress>(`/api/generator/runs/${encodeURIComponent(runId)}`)
}

/** Resumes a halted or interrupted run: it finds each unsettled row before re-sending it. */
export function resumeGeneration(project: Project, runId: string): Promise<{ runId: string }> {
  return apiPost<{ runId: string }>(
    `/api/generator/runs/${encodeURIComponent(runId)}/resume?${targetQuery(project.domain, project.project)}`,
    {},
    true,
  )
}

/**
 * Previews (execute false) or executes a cleanup. Executing needs the digest of the preview the
 * operator approved; anything that changed since is refused rather than deleted.
 */
export function cleanupGeneration(
  project: Project,
  runId: string,
  mode: CleanupMode,
  execute: boolean,
  previewedDigest?: string,
): Promise<CleanupResponse> {
  return apiPost<CleanupResponse>(
    `/api/generator/runs/${encodeURIComponent(runId)}/cleanup?${targetQuery(project.domain, project.project)}`,
    execute ? { mode, execute: true, previewedDigest } : { mode },
    execute,
  )
}

/**
 * My Homepage's project census (P7b, probe 69): one project's record counts per collection, read live. A collection
 * that could not be read is in `errors` and absent from `counts` - never shown as zero.
 */
export interface Census {
  project: string
  /** UTC, when the BFF read it. */
  readAt: string
  counts: Record<string, number>
  errors: Record<string, string>
}

export function fetchCensus(project: string): Promise<Census> {
  return apiGet<Census>(`/api/home/census${projectQuery(project)}`)
}

/** A "changes since" starting point for one collection, in ALM's own clock (P7b). Ids and timestamps only. */
export interface HomeMark {
  collection: string
  /** The newest last-modified at marking time, ALM server time; null when nothing carried one. */
  mark: string | null
  /** Ids whose last-modified equals `mark` - not changes when a later `>= mark` query returns them. */
  atMark: string[]
  ids: string[]
  /** False when ALM keeps no last-modified for this collection (probe 69: req-traces). */
  tracksModified: boolean
  error: string | null
}

export interface HomeMarker {
  project: string
  readAt: string
  collections: HomeMark[]
}

export interface HomeChange {
  id: string | null
  name: string | null
  /** ALM server time, verbatim. */
  lastModified: string
}

export interface HomeChanges {
  collection: string
  total: number
  rows: HomeChange[]
  error: string | null
}

export function fetchHomeMarker(project: string): Promise<HomeMarker> {
  return apiGet<HomeMarker>(`/api/home/marker${projectQuery(project)}`)
}

export function fetchHomeChanges(project: string, collection: string, since: string): Promise<HomeChanges> {
  return apiGet<HomeChanges>(
    `/api/home/changes${projectQuery(project)}&collection=${encodeURIComponent(collection)}&since=${encodeURIComponent(since)}`,
  )
}

export function fetchHomeRecent(project: string, limit: number): Promise<HomeChanges[]> {
  return apiGet<HomeChanges[]>(`/api/home/recent${projectQuery(project)}&limit=${limit}`)
}

/** Schema drift (P7b #4): one project's customization snapshot. A part ALM would not give is null + an error. */
export interface SchemaField {
  name: string
  label: string
  type: string | null
  required: boolean
  editable: boolean
  system: boolean
  virtual: boolean
  multiValue: boolean
  size: number
  /** The bound lookup list's NAME (ids differ per project), or `#id` when unresolved, or null. */
  list: string | null
  references: string | null
  udf: boolean
}

export interface SchemaEntity {
  entity: string
  fields: SchemaField[] | null
  subtypes: string[] | null
  errors: Record<string, string>
}

export interface SchemaSnapshot {
  project: string
  readAt: string
  entities: SchemaEntity[]
  lists: { name: string; values: string[] }[]
  listsError: string | null
}

export function fetchSchema(project: string, fresh: boolean): Promise<SchemaSnapshot> {
  return apiGet<SchemaSnapshot>(`/api/home/schema${projectQuery(project)}${fresh ? '&fresh=true' : ''}`)
}

/** Every test instance under a Test Lab folder, sub-folders included (user, 2026-12-04). */
export interface FolderInstances {
  folderId: string
  /** The folder itself plus every descendant that was searched. */
  folders: number
  testSets: { id: string; name: string; folderId: string }[]
  /** Grouped by test set (sets by name), then by name. */
  instances: { id: string; name: string; status: string; execDate: string; testSetId: string; testId: string }[]
  /** More than one view reads: the list is a prefix and the UI must say so. */
  truncated: boolean
}

export function fetchFolderInstances(project: string, folderId: string): Promise<FolderInstances> {
  return apiGet<FolderInstances>(`/api/testlab/folders/${encodeURIComponent(folderId)}/instances${projectQuery(project)}`)
}

/** Data quality (P7b #5). `kind`: orphan | duplicate | empty-required; `samples` is at most 20 of `count`. */
export interface QualityFinding {
  kind: 'orphan' | 'duplicate' | 'empty-required'
  collection: string
  field: string
  /** orphan: the entity pointed at; duplicate: "same parent" or null; empty-required: the field's label. */
  target: string | null
  count: number
  samples: { id: string | null; name: string | null; detail: string | null }[]
}

export interface QualityReport {
  project: string
  readAt: string
  findings: QualityFinding[]
  checkedRows: Record<string, number>
  /** collection -> why it was not checked (unreadable, more rows than one check reads). */
  errors: Record<string, string>
}

/** My Homepage's connection-health card (P7b #6): `GET /api/home/health`. */
export interface Health {
  checkedAt: string
  alm: { ok: boolean; millis: number; problem: string | null }
  pool: { live: number; idle: number; max: number }
  upstream: {
    windowMinutes: number
    read5xx: number
    readFailed: number
    sessionsDropped: number
    writeUnknown: number
    last: string | null
    lastKind: 'READ_5XX' | 'READ_FAILED' | 'SESSION_DROPPED' | 'WRITE_UNKNOWN' | null
    lastStatus: number
  }
  /** `reachable` is null when this server has no add-on configured. */
  sidecar: { configured: boolean; reachable: boolean | null; otaRegistered: boolean | null; bits: number | null }
  runs: {
    runId: string
    thisProject: boolean
    project: string
    startedAt: string | null
    total: number
    state: 'RUNNING' | 'HALTED' | 'FINISHED' | 'INTERRUPTED' | null
    done: number
  }[]
  runsProblem: string | null
}

export function fetchHealth(project: string): Promise<Health> {
  return apiGet<Health>(`/api/home/health${projectQuery(project)}`)
}

export function fetchQuality(project: string): Promise<QualityReport> {
  return apiGet<QualityReport>(`/api/home/quality${projectQuery(project)}`)
}
