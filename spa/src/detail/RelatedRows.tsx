import { useEffect, useRef, useState } from 'react'
import type {
  GridColumn,
  LinkTarget,
  RelatedTab,
  RelatedTable,
  RelatedTableRows,
} from '../api/client.ts'
import {
  ApiError,
  attachmentFileUrl,
  deleteAttachment,
  deleteRecord,
  fetchTabRows,
  isScopable,
  uploadAttachment,
} from '../api/client.ts'
import { renderCell } from '../grid/renderers.tsx'
import { LinkPicker } from './LinkPicker.tsx'
import { ParameterAdder } from './ParameterAdder.tsx'
import './RelatedRows.css'
import { linkedBelow } from './linkedBelow.ts'
import { recordNoun } from '../shell/nouns.ts'

interface Props {
  project: string
  collection: string
  entityId: string
  tab: RelatedTab
  /** Follow a row to the record it links to, in its own module and in its place in the tree. */
  onNavigate: (target: LinkTarget) => void
  /**
   * Open this table's rows as the main grid, scoped to the open record.
   *
   * Absent when the host has nowhere to open them — the pane must not draw a button whose only
   * outcome would be a screen that lies about what it is showing.
   */
  onDrillIn?: (table: RelatedTable) => void
  /**
   * Whether this project accepts writes, which is what gates Link and Unlink.
   *
   * ⚠️ The same flag the record's own Edit button uses. Since the sandbox-only rule was lifted,
   * enrolment is the only control over which projects are writable, so a tab that offered Link on a
   * read-only project would be offering to write into another team's live data.
   */
  writable: boolean
}

type Status = 'loading' | 'ready' | 'missing' | 'error'

/**
 * ALM's own column set per link table, pinned by FIELD NAME.
 *
 * Read off the stock client's grids and then checked against live field metadata, because the two
 * do not line up the way the captions suggest:
 *
 * | ALM's caption            | actual field            |
 * |--------------------------|-------------------------|
 * | Coverage Type            | `entity-type`           |
 * | Coverage Status          | `status`                |
 * | Linked By Status         | `second-endpoint-status`|
 * | Linked Entity Type       | `second-endpoint-type`  |
 * | Trace Comment            | `comment`               |
 * | Size                     | `file-size`             |
 *
 * Matched by name and never by label, for the reason ADR 0005 exists: labels are per-project
 * customization, so pinning "Entity Name" would silently drop the column on the first project that
 * renamed it, while pinning `entity-name` shows each project's own wording as its header.
 *
 * ⚠️ Two of ALM's columns are deliberately absent here — "Defect: Summary" and "Req: Name". They
 * are not columns of the join table at all; they come from the far-end record, and the server
 * resolves them separately into {@link LinkTarget.name}, which this component renders as its own
 * Name column. Taking the join's `second-endpoint-name` instead would have been the obvious move and
 * would have shown, on a requirement's Linked Defects tab, the requirement's own name in every row.
 */
const COLUMNS_BY_COLLECTION: Record<string, string[]> = {
  'requirement-coverages': ['entity-type', 'entity-name', 'status', 'coverage-mode'],
  'defect-links': ['second-endpoint-type', 'second-endpoint-status', 'link-type', 'comment'],
  'req-traces': ['comment', 'owner', 'last-modified'],
  attachments: ['name', 'file-size', 'last-modified'],
  // `ref-count` is how many step references use the parameter — the number that says whether
  // removing it breaks a step (probe 41).
  'test-parameters': ['name', 'default-value', 'description', 'ref-count'],
}

/** How many design-step references use a parameter row, from its `ref-count`. 0 when unknown. */
function usesOf(values: Record<string, string[]>): number {
  const n = Number(values['ref-count']?.[0] ?? '0')
  return Number.isFinite(n) && n > 0 ? n : 0
}

/** Fallback ordering for a link table this build has no pinned set for — a project may define one. */
const PREFERRED = [
  'entity-name',
  'name',
  'entity-type',
  'coverage-mode',
  'status',
  'second-endpoint-status',
  'second-endpoint-type',
  'link-type',
  'comment',
  'owner',
  'last-modified',
]

const MAX_COLUMNS = 5

function chooseColumns(columns: GridColumn[], collection: string): GridColumn[] {
  const byName = new Map(columns.map((c) => [c.name, c]))

  const pinned = COLUMNS_BY_COLLECTION[collection]
  if (pinned) {
    // Only the ones this project actually has: a project that deactivated a field must lose the
    // column, not render an empty one.
    const chosen = pinned.map((n) => byName.get(n)).filter((c): c is GridColumn => c !== undefined)
    if (chosen.length > 0) return chosen
  }

  const chosen: GridColumn[] = []
  for (const name of PREFERRED) {
    const col = byName.get(name)
    if (col && !chosen.includes(col)) chosen.push(col)
    if (chosen.length >= MAX_COLUMNS) return chosen
  }
  // Top up in metadata order, skipping ids — the linked record's id gets its own leading column,
  // and a row of raw foreign keys reads as noise.
  for (const col of columns) {
    if (chosen.includes(col)) continue
    if (col.name === 'id' || col.name.endsWith('-id')) continue
    chosen.push(col)
    if (chosen.length >= MAX_COLUMNS) break
  }
  return chosen
}

/**
 * One related-entity tab's contents: one table per far end.
 *
 * Loads on open rather than with the record — ALM's own dialog does the same, and a record with six
 * tabs would otherwise fire six queries nobody asked for.
 */
export function RelatedRows({
  project,
  collection,
  entityId,
  tab,
  onNavigate,
  onDrillIn,
  writable,
}: Props) {
  const [tables, setTables] = useState<RelatedTableRows[] | null>(null)
  const [status, setStatus] = useState<Status>('loading')
  const [error, setError] = useState<string | null>(null)
  /** Bumped after a link or an unlink, to re-read this tab's rows. */
  const [reload, setReload] = useState(0)

  /**
   * Which record and tab the rows on screen belong to.
   *
   * ⚠️ A reload after a write keeps the current table mounted; only a NEW record or tab blanks it
   * to the skeleton. Found live in Firefox: blanking on every reload unmounted the table, and with
   * it the upload's "attached as a1.txt" note — set a moment earlier and gone before anyone saw it.
   * A component test passed throughout, because it matched the note in the instant before the
   * reload landed.
   */
  const identity = `${project}|${collection}|${entityId}|${tab.key}`
  const shownFor = useRef<string | null>(null)

  useEffect(() => {
    let cancelled = false
    if (shownFor.current !== identity) {
      // Another record's rows must never sit under this record's header, even for a moment.
      setTables(null)
      setStatus('loading')
    }
    setError(null)

    fetchTabRows(project, collection, entityId, tab.key)
      .then((result) => {
        if (cancelled) return
        shownFor.current = identity
        setTables(result)
        setStatus('ready')
      })
      .catch((err: unknown) => {
        if (cancelled) return
        if (err instanceof ApiError && err.status === 404) {
          setStatus('missing')
          return
        }
        setError(err instanceof ApiError ? err.message : 'Could not load these records.')
        setStatus('error')
      })

    return () => {
      cancelled = true
    }
  }, [project, collection, entityId, tab.key, reload, identity])

  // A reload with rows already on screen keeps showing them — see `shownFor`.
  if (status === 'loading' && !tables) {
    return (
      <div className="related-skeleton" role="status" aria-label={`Loading ${tab.label}`}>
        {Array.from({ length: 4 }, (_, i) => (
          <div key={i} className="related-skeleton-row" />
        ))}
      </div>
    )
  }

  if (status === 'missing') {
    return (
      <p className="related-empty">
        This project no longer has a “{tab.label}” tab for {recordNoun(collection, true)}.
      </p>
    )
  }

  if (status === 'error' || !tables) {
    return (
      <p className="related-empty related-error" role="alert">
        {error ?? 'The server did not return these records.'}
      </p>
    )
  }

  return (
    <>
      {tables.map((table) => {
        // The rows and the scope live in different payloads: these rows came from the tab-rows
        // endpoint, while the scope column is metadata on the strip. Matched by key rather than by
        // position, because a table the strip drops for being unreadable would shift the order.
        const meta = tab.tables.find((t) => t.key === table.tableKey)
        return (
          <LinkTable
            key={table.tableKey}
            table={table}
            // A single-table tab does not need a caption repeating the tab's own name; two or more
            // do, because "Trace From" and "Trace To" are only distinguishable by theirs.
            showCaption={tables.length > 1}
            onNavigate={onNavigate}
            owner={{ project, collection, entityId }}
            tab={tab}
            meta={meta}
            writable={writable}
            onChanged={() => setReload((n) => n + 1)}
            onDrillIn={
              onDrillIn && meta && isScopable(meta) ? () => onDrillIn(meta) : undefined
            }
          />
        )
      })}
      <Provenance tab={tab} />
    </>
  )
}

interface LinkTableProps {
  table: RelatedTableRows
  showCaption: boolean
  onNavigate: (target: LinkTarget) => void
  /** Present only when these rows can actually be opened as a grid — see {@link isScopable}. */
  onDrillIn?: () => void
  /**
   * The record these rows hang off, for building attachment download links.
   *
   * Passed for every table and used only by the attachments one, because the URL needs the OWNING
   * record — an attachment is a sub-resource of the record it is filed against, not a collection
   * with ids of its own to look up.
   */
  owner: { project: string; collection: string; entityId: string }
  /** The tab these rows belong to — half of the address a link create is posted to. */
  tab: RelatedTab
  /**
   * This table's entry on the strip, which is where `link` lives.
   *
   * Undefined when the strip and the rows disagree, which happens if a table was dropped between
   * the two reads. Linking is simply not offered then, rather than guessed at.
   */
  meta: RelatedTable | undefined
  writable: boolean
  /** Re-read the tab after a committed link or unlink. */
  onChanged: () => void
}

function LinkTable({
  table,
  showCaption,
  onNavigate,
  onDrillIn,
  owner,
  tab,
  meta,
  writable,
  onChanged,
}: LinkTableProps) {
  const canDrillIn = onDrillIn !== undefined
  const [picking, setPicking] = useState(false)
  /** The link row awaiting its second click — see the Unlink button. */
  const [confirming, setConfirming] = useState<string | null>(null)
  const [unlinkError, setUnlinkError] = useState<string | null>(null)

  /**
   * Whether this table takes new links.
   *
   * ⚠️ Comes from the server's derived shape, never from the collection name. Three collections are
   * linkable and the rest are not, and the server decides which — a check here would be a second
   * copy of that rule, in the layer least able to enforce it.
   */
  const linkable = meta?.link != null && writable
  /**
   * Whether this table's name column should be a download link, and whether files can be attached.
   *
   * ⚠️ Keyed on the COLLECTION, not on the tab's label or key. A project can rename the tab;
   * it cannot rename the collection, and a link built for the wrong table would point at an
   * endpoint that answers 400 for every row.
   */
  const isAttachments = table.grid.collection === 'attachments'
  /** Attach and remove files. Gated on the same project-writable flag as Link and Edit. */
  const attachable = isAttachments && writable
  /**
   * A test's parameters: added through their own route, removed like any row with an id.
   *
   * Keyed on the rows' collection AND the owner being a test — the add route is a test's, and
   * a parameter table reached from anywhere else would post to an owner that cannot hold one.
   */
  const isParameters = table.grid.collection === 'test-parameters'
  const parameterEditable = isParameters && owner.collection === 'tests' && writable
  /** Whether rows get a remove button — a link row, a file, or a parameter. */
  const removable = linkable || attachable || parameterEditable
  const [addingParameter, setAddingParameter] = useState(false)
  /** The id of the parameter open for editing, if any. One form at a time, add or edit. */
  const [editingParameter, setEditingParameter] = useState<string | null>(null)

  const fileInput = useRef<HTMLInputElement>(null)
  const [uploading, setUploading] = useState(false)
  /** The last upload's outcome, when it needs saying: a rename, an unknown, a refusal. */
  const [uploadNote, setUploadNote] = useState<{
    tone: 'info' | 'warn' | 'error'
    text: string
  } | null>(null)

  async function attach(file: File) {
    setUploading(true)
    setUploadNote(null)
    try {
      const result = await uploadAttachment(owner.project, owner.collection, owner.entityId, file)
      if (result.kind === 'committed') {
        // "attached" is the plain case. Anything else is a rename — ALM's (a duplicate name,
        // probe 40) or ours (a character a header cannot carry) — and the user must see the name
        // the file now has, or they will look for it under the one they chose.
        if (result.detail && result.detail !== 'attached') {
          setUploadNote({ tone: 'info', text: `Attached as ${result.detail.replace(/^attached as /, '')}` })
        }
        onChanged()
      } else if (result.kind === 'unknown') {
        // ⚠️ No "try again". A second upload is not a retry: ALM stores it as a NEW file under a new
        // name. A verified unknown found the file, so the list is refreshed to show it.
        if (result.verified) onChanged()
        setUploadNote({ tone: 'warn', text: result.detail })
      } else if (result.kind === 'rejected') {
        setUploadNote({ tone: 'error', text: result.detail || 'ALM refused the file.' })
      } else {
        setUploadNote({ tone: 'error', text: 'The file could not be attached.' })
      }
    } catch (err: unknown) {
      setUploadNote({
        tone: 'error',
        text: err instanceof ApiError ? err.message : 'The file could not be attached.',
      })
    } finally {
      setUploading(false)
      // Cleared so choosing the same file again still fires `change`.
      if (fileInput.current) fileInput.current.value = ''
    }
  }

  async function unlink(linkRowId: string) {
    setConfirming(null)
    setUnlinkError(null)
    // ⚠️ Deletes the LINK ROW, in the link collection — not the record at either end. `table.grid`
    // is the join table, so `row.id` is the join row's own id, which is exactly what must be
    // deleted. Passing the far-end id here would delete the linked record itself.
    //
    // An attachment is the same shape one level down: `row.id` is the FILE's id, removed through
    // its owning record, never as a record of its own.
    const result = isAttachments
      ? await deleteAttachment(owner.project, owner.collection, owner.entityId, linkRowId)
      : await deleteRecord(owner.project, table.grid.collection, linkRowId)
    // ⚠️ A VERIFIED unknown counts as gone. Probe 39 watched a coverage delete answer HTTP 500 with
    // the row genuinely removed — and on this project that is the normal answer, not a rare one.
    // Refreshing only on `committed` would leave the removed link on screen, inviting a second
    // delete of a row that no longer exists.
    if (result.kind === 'committed' || (result.kind === 'unknown' && result.verified)) {
      onChanged()
      return
    }
    // An unlink has no editor to keep open and nothing to preserve, so the whole outcome collapses
    // to one line above the table. `unknown` still says what it always says: go and look, do not
    // press again. Probe 38 saw a DELETE answer HTTP 500 with the row genuinely gone.
    const what = isAttachments ? 'attachment' : isParameters ? 'parameter' : 'link'
    setUnlinkError(
      result.kind === 'unknown'
        ? `ALM returned a server error and the ${what} may or may not have been removed. Reload the record to see.`
        : `The ${what} could not be removed.`,
    )
  }
  const columns = chooseColumns(table.grid.columns, table.grid.collection)
  const targets = Object.values(table.targets)
  const hasTargets = targets.length > 0
  // Only give the far-end name a column when something is actually in it: attachments have no far
  // end at all, and an always-present column of dashes is worse than no column.
  const hasNames = targets.some((t) => t.name !== '')

  return (
    <section className="related-section">
      {(showCaption || canDrillIn || linkable || attachable || parameterEditable) && (
        <div className="related-caption-row">
          {showCaption && <h3 className="related-caption">{table.label}</h3>}
          {linkable && meta && (
            <button
              type="button"
              className="related-link-add"
              onClick={() => setPicking((open) => !open)}
              aria-expanded={picking}
              title={`Link a ${meta.targetEntity.replace(/-/g, ' ')} to this record`}
            >
              {picking ? 'Cancel' : 'Link…'}
            </button>
          )}
          {attachable && (
            <>
              {/* A real <input type=file>, visually hidden, driven by a real button: the button
                  keeps the tab's look and focus ring, the input keeps the browser's own picker. */}
              <input
                ref={fileInput}
                type="file"
                className="sr-only"
                tabIndex={-1}
                aria-hidden="true"
                data-testid="attach-input"
                onChange={(e) => {
                  const file = e.target.files?.[0]
                  if (file) void attach(file)
                }}
              />
              <button
                type="button"
                className="related-link-add"
                onClick={() => fileInput.current?.click()}
                disabled={uploading}
                title="Attach a file to this record"
              >
                {uploading ? 'Attaching…' : 'Attach file…'}
              </button>
            </>
          )}
          {parameterEditable && (
            <button
              type="button"
              className="related-link-add"
              onClick={() => {
                setEditingParameter(null)
                setAddingParameter((open) => !open)
              }}
              aria-expanded={addingParameter}
              title="Add a parameter to this test"
            >
              {addingParameter ? 'Cancel' : 'Add parameter…'}
            </button>
          )}
          {canDrillIn && (
            <button
              type="button"
              className="related-drillin"
              onClick={onDrillIn}
              // ALM's Test Lab is the case this was built for, but nothing here is about test sets:
              // any related table naming a scope column can be opened the same way.
              title={`Open ${table.label} as a full grid`}
            >
              Open as grid
            </button>
          )}
        </div>
      )}

      {picking && meta && (
        <LinkPicker
          project={owner.project}
          collection={owner.collection}
          entityId={owner.entityId}
          tab={tab}
          table={meta}
          // The far-end ids already on screen. Built from `targets` rather than from the row values
          // because a target's id is the LINKED record's, while the row's own id belongs to the
          // join — and it is the linked record the picker is offering.
          linkedIds={new Set(Object.values(table.targets).map((t) => t.id))}
          onLinked={onChanged}
          onClose={() => setPicking(false)}
        />
      )}

      {addingParameter && parameterEditable && (
        <ParameterAdder
          project={owner.project}
          testId={owner.entityId}
          existingNames={table.grid.rows.map((r) => r.values.name?.[0] ?? '').filter(Boolean)}
          onAdded={onChanged}
          onClose={() => setAddingParameter(false)}
        />
      )}

      {(() => {
        const row = parameterEditable && editingParameter !== null
          ? table.grid.rows.find((r) => r.id === editingParameter)
          : undefined
        if (!row) return null
        const ownName = (row.values.name?.[0] ?? '').toLowerCase()
        return (
          <ParameterAdder
            // Keyed by row so switching from one parameter's edit to another's starts fresh.
            key={row.id}
            project={owner.project}
            testId={owner.entityId}
            existingNames={table.grid.rows
              .filter((r) => r.id !== row.id)
              .map((r) => r.values.name?.[0] ?? '')
              .filter((n) => n !== '' && n.toLowerCase() !== ownName)}
            editing={{ id: row.id, values: row.values }}
            onAdded={onChanged}
            onClose={() => setEditingParameter(null)}
          />
        )
      })()}

      {uploadNote && (
        <p
          className={`related-note related-note-${uploadNote.tone}`}
          role={uploadNote.tone === 'info' ? 'status' : 'alert'}
        >
          {uploadNote.text}
        </p>
      )}

      {unlinkError && (
        <p className="related-empty related-error" role="alert">
          {unlinkError}
        </p>
      )}

      {table.grid.rows.length === 0 ? (
        <p className="related-empty">
          {isAttachments
            ? 'No files attached yet.'
            : isParameters
              ? 'This test has no parameters.'
              : 'Nothing linked here yet.'}
        </p>
      ) : (
        <>
          <div className="related-scroll">
            <table className="related-table">
              <thead>
                <tr>
                  {/* The linked record's OWN id, not the link row's. This is the column ALM leads
                      with ("Defect ID") and the one that makes a row followable. */}
                  {hasTargets && <th scope="col">ID</th>}
                  {/* ALM's "Defect: Summary" / "Req: Name" — the far record's own name, not the
                      join row's. See COLUMNS_BY_COLLECTION. */}
                  {hasNames && <th scope="col">Name</th>}
                  {columns.map((col) => (
                    <th key={col.name} scope="col" title={`${col.name} · ${col.type}`}>
                      {col.label || col.name}
                    </th>
                  ))}
                  {/* No caption: the column holds one action per row and a header for it would
                      read as a data column. `scope="col"` still names it for a screen reader. */}
                  {removable && (
                    <th scope="col" className="related-unlink-head">
                      <span className="sr-only">
                        {isAttachments ? 'Remove file' : isParameters ? 'Edit or remove parameter' : 'Remove link'}
                      </span>
                    </th>
                  )}
                </tr>
              </thead>
              <tbody>
                {table.grid.rows.map((row) => {
                  const target = table.targets[row.id]
                  const paramName = row.values.name?.[0] ?? `parameter ${row.id}`
                  // ⚠️ ALM lets a parameter a step still uses be deleted, answers 200, and rewrites
                  // the step's <<<token>>> into plain text (probe 41). The confirm says so.
                  const uses = isParameters ? usesOf(row.values) : 0
                  return (
                    <tr key={row.id}>
                      {hasTargets && (
                        <td className="related-idcell">
                          {target ? (
                            <button
                              type="button"
                              className="related-link"
                              onClick={() => onNavigate(target)}
                              title={`Open ${target.entity} ${target.id}`}
                            >
                              {target.id}
                            </button>
                          ) : (
                            // A row whose far end this build cannot open shows a plain id rather
                            // than a link that goes nowhere.
                            <span className="related-idmissing">—</span>
                          )}
                        </td>
                      )}
                      {hasNames && (
                        <td className="related-namecell" title={target?.name}>
                          {target?.name || <span className="related-idmissing">—</span>}
                        </td>
                      )}
                      {columns.map((col) => {
                        if (isAttachments && col.name === 'name') {
                          const fileName = row.values.name?.[0] ?? ''
                          return (
                            <td key={col.name}>
                              {/* A plain link: the BFF answers with
                                  `Content-Disposition: attachment`, so the browser saves the file
                                  and streams it without the SPA touching the bytes.

                                  ⚠️ No `target="_blank"` and no `download` attribute. A new tab
                                  for a download flashes an empty tab and closes it, and `download`
                                  would let the page propose a filename for a file it never read —
                                  the server names it, from the name ALM holds. */}
                              <a
                                className="related-download"
                                href={attachmentFileUrl(
                                  owner.project,
                                  owner.collection,
                                  owner.entityId,
                                  row.id,
                                )}
                                title={`Download ${fileName || `attachment ${row.id}`}`}
                              >
                                {fileName || `attachment ${row.id}`}
                              </a>
                            </td>
                          )
                        }
                        return <td key={col.name}>{renderCell(col, row.values[col.name] ?? [])}</td>
                      })}
                      {removable && (
                        <td className="related-unlink-cell">
                          {parameterEditable && confirming !== row.id && (
                            <button
                              type="button"
                              className="related-unlink related-edit"
                              onClick={() => {
                                setAddingParameter(false)
                                setEditingParameter((id) => (id === row.id ? null : row.id))
                              }}
                              aria-label={`Edit parameter ${paramName}`}
                              aria-expanded={editingParameter === row.id}
                              title="Edit this parameter's name, default value or description"
                            >
                              ✎
                            </button>
                          )}
                          {/* Two clicks, not a confirm dialog. Removing a link destroys no record
                              and is undone by linking again, so a modal would be heavier than the
                              action — but a single click in a dense table is too easy to hit by
                              accident, and the row that vanishes is not obviously recoverable to
                              someone who did not mean to press it. */}
                          {linkedBelow(table.grid.collection, owner.collection, row) ? (
                            <span
                              className="related-indirect"
                              title="ALM lists this link here because it is on a record below this one. Unlink it there."
                            >
                              on its {linkedBelow(table.grid.collection, owner.collection, row)}
                            </span>
                          ) : confirming === row.id ? (
                            <button
                              type="button"
                              className="related-unlink related-unlink-confirm"
                              onClick={() => void unlink(row.id)}
                              aria-label={
                                isAttachments
                                  ? `Confirm removing ${row.values.name?.[0] ?? `attachment ${row.id}`}`
                                  : isParameters
                                    ? `Confirm removing parameter ${paramName}` +
                                      (uses > 0 ? `, which ${uses === 1 ? 'a step uses' : `${uses} step references use`}` : '')
                                  : target
                                    ? `Confirm unlinking ${target.entity} ${target.id}`
                                    : `Confirm removing link ${row.id}`
                              }
                              // Looking away cancels. The armed state is the only thing standing
                              // between a stray click and a removed link, so it must not survive
                              // the user moving on to something else.
                              onBlur={() => setConfirming((id) => (id === row.id ? null : id))}
                              autoFocus
                            >
                              {uses > 0 ? 'Used in steps — remove?' : 'Remove?'}
                            </button>
                          ) : (
                            <button
                              type="button"
                              className="related-unlink"
                              onClick={() => setConfirming(row.id)}
                              // ⚠️ aria-label, not title alone. The button's content is a glyph, so
                              // its accessible name would be "✕" — the same meaningless name on
                              // every row of the table. Found by a component test asking for the
                              // button the way a screen reader would.
                              aria-label={
                                isAttachments
                                  ? `Remove ${row.values.name?.[0] ?? `attachment ${row.id}`}`
                                  : isParameters
                                    ? `Remove parameter ${paramName}`
                                  : target
                                    ? `Unlink ${target.entity} ${target.id}`
                                    : `Remove link ${row.id}`
                              }
                              title={
                                isAttachments
                                  ? 'Remove this file from the record'
                                  : isParameters
                                    ? uses > 0
                                      ? 'Remove this parameter — steps that use it keep their text, but it stops being a parameter'
                                      : 'Remove this parameter from the test'
                                  : target
                                    ? `Unlink ${target.entity} ${target.id}`
                                    : 'Remove this link'
                              }
                            >
                              ✕
                            </button>
                          )}
                        </td>
                      )}
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
          <p className="related-count">
            {table.grid.rows.length}{' '}
            {(() => {
              const noun = isAttachments ? 'file' : isParameters ? 'parameter' : 'record'
              return table.grid.rows.length === 1 ? noun : `${noun}s`
            })()}
            {/* Never "of N": the server's TotalResults describes the page, not the collection. */}
            {table.grid.page.mayHaveMore && ' — more may exist'}
          </p>
        </>
      )}
    </section>
  )
}

/**
 * Where these rows came from.
 *
 * Present because the tab set is a reduction of ALM's relation list, not a copy of ALM's dialog: a
 * tab can legitimately show something unexpected, and the relation names are the first thing anyone
 * debugging that will want. ⚠️ For them only: the collection and relation names are ALM's REST internals, so they
 * sit in a data attribute for the inspector rather than on screen (critique 2026-12-04: `req-traces` leaked).
 */
function Provenance({ tab }: { tab: RelatedTab }) {
  return (
    <span
      className="related-provenance"
      hidden
      data-collection={tab.collection}
      data-relations={tab.relations.join(', ')}
    />
  )
}
