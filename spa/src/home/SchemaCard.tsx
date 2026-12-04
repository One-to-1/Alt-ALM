import { useRef, useState } from 'react'
import type { Project, SchemaSnapshot } from '../api/client.ts'
import { ApiError, fetchSchema } from '../api/client.ts'
import { InfoTip } from '../shell/InfoTip.tsx'
import { differences, diffSchemas, parseSchemaFile, toSchemaFile, type EntityDiff, type ListDiff } from './schema.ts'

const key = (p: Project) => `${p.domain}/${p.project}`
const FILE = '__file__'

function errorText(err: unknown, fallback: string): string {
  return err instanceof ApiError ? (err.detail ?? err.message) : err instanceof Error ? err.message : fallback
}

function download(name: string, data: unknown) {
  const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }))
  const a = document.createElement('a')
  a.href = url
  a.download = name
  a.click()
  URL.revokeObjectURL(url)
}

/**
 * Schema drift (P7b #4): two projects' customization side by side - fields, their labels, types, required rules,
 * sizes and lists, the user-defined fields, each entity's subtypes, and every lookup list's values. B can be another
 * enrolled project or a schema file exported elsewhere (another ALM instance, or this project before a change).
 */
export function SchemaCard({ projects, current }: { projects: Project[]; current: string | null }) {
  const first = current ?? (projects[0] ? key(projects[0]) : '')
  const [a, setA] = useState(first)
  const [b, setB] = useState(() => projects.map(key).find((k) => k !== first) ?? first)
  const [fresh, setFresh] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [fileB, setFileB] = useState<{ schema: SchemaSnapshot; exportedAt: string } | null>(null)
  const [result, setResult] = useState<{ a: SchemaSnapshot; b: SchemaSnapshot; bLabel: string } | null>(null)
  const fileInput = useRef<HTMLInputElement>(null)

  const nameOf = (k: string) => projects.find((p) => key(p) === k)?.project ?? k

  const compare = async () => {
    setBusy(true)
    setError(null)
    try {
      const sa = await fetchSchema(a, fresh)
      let sb: SchemaSnapshot
      let bLabel: string
      if (b === FILE) {
        if (!fileB) throw new Error('Choose a schema file for B first.')
        sb = fileB.schema
        bLabel = `the file (${fileB.exportedAt ? new Date(fileB.exportedAt).toLocaleString() : 'undated'})`
      } else {
        sb = await fetchSchema(b, fresh)
        bLabel = nameOf(b)
      }
      setResult({ a: sa, b: sb, bLabel })
    } catch (err) {
      setError(errorText(err, 'The schemas could not be read.'))
    } finally {
      setBusy(false)
    }
  }

  const exportA = async () => {
    setBusy(true)
    setError(null)
    try {
      const s = result?.a.project === a ? result.a : await fetchSchema(a, fresh)
      download(`alt-alm-schema-${new Date().toISOString().slice(0, 19).replace(/[:T]/g, '-')}.json`, toSchemaFile(s))
    } catch (err) {
      setError(errorText(err, 'The schema could not be read.'))
    } finally {
      setBusy(false)
    }
  }

  const loadFile = async (file: File | undefined) => {
    if (!file) return
    try {
      const f = parseSchemaFile(await file.text())
      setFileB({ schema: f.schema, exportedAt: f.exportedAt })
      setB(FILE)
      setError(null)
    } catch (err) {
      setError(errorText(err, 'That file could not be read.'))
    }
  }

  const diff = result ? diffSchemas(result.a, result.b) : null
  const total = diff ? diff.entities.reduce((n, e) => n + differences(e), 0) : 0
  const listTotal = diff ? diff.lists.onlyA.length + diff.lists.onlyB.length + diff.lists.changed.length : 0

  return (
    <section className="home-card" aria-labelledby="schema-title">
      <div className="home-card-head">
        <h3 id="schema-title">
          Schema drift{' '}
          <InfoTip label="Schema drift">
            Two projects’ customization side by side: every field of the main entities with its label, type, required
            rule, size and lookup list, the user-defined fields, the subtypes, and every lookup list’s values. Lists
            are matched by name - their ids differ per project. B can also be a schema file exported here earlier,
            from another ALM instance or from this project before a change. Metadata only; no records are read.
          </InfoTip>
        </h3>
      </div>

      <div className="home-schema-controls">
        <label>
          A{' '}
          <select className="field" value={a} onChange={(e) => setA(e.target.value)}>
            {projects.map((p) => (
              <option key={key(p)} value={key(p)}>
                {p.project}
              </option>
            ))}
          </select>
        </label>
        <label>
          B{' '}
          <select
            className="field"
            value={b}
            onChange={(e) => {
              if (e.target.value === FILE && !fileB) fileInput.current?.click()
              else setB(e.target.value)
            }}
          >
            {projects.map((p) => (
              <option key={key(p)} value={key(p)}>
                {p.project}
              </option>
            ))}
            <option value={FILE}>{fileB ? 'The schema file' : 'A schema file…'}</option>
          </select>
        </label>
        <label className="home-watch">
          <input type="checkbox" checked={fresh} onChange={(e) => setFresh(e.target.checked)} /> Re-read from ALM
        </label>
        <button type="button" className="btn" onClick={compare} disabled={busy || (a === b && b !== FILE)}>
          {busy ? 'Reading…' : 'Compare'}
        </button>
        <button type="button" className="btn btn-quiet" onClick={exportA} disabled={busy}>
          Export A as JSON
        </button>
        <button type="button" className="btn btn-quiet" onClick={() => fileInput.current?.click()}>
          Load a file as B…
        </button>
        <input
          ref={fileInput}
          type="file"
          accept="application/json,.json"
          className="sr-only"
          tabIndex={-1}
          aria-hidden="true"
          onChange={(e) => {
            void loadFile(e.target.files?.[0])
            e.target.value = ''
          }}
        />
      </div>

      {error && (
        <p className="home-note home-note-error" role="alert">
          {error}
        </p>
      )}

      {diff && result && (
        <>
          <p className="home-note" role="status">
            {total + listTotal === 0
              ? `${nameOf(result.a.project)} and ${result.bLabel} match on everything compared.`
              : `${total} field and subtype ${total === 1 ? 'difference' : 'differences'} and ${listTotal} lookup-list ${
                  listTotal === 1 ? 'difference' : 'differences'
                } between A (${nameOf(result.a.project)}) and B (${result.bLabel}).`}
          </p>
          <div className="home-schema">
            {diff.entities.map((e) => (
              <EntitySection key={e.entity} d={e} />
            ))}
            <ListSection d={diff.lists} />
          </div>
        </>
      )}
    </section>
  )
}

function EntitySection({ d }: { d: EntityDiff }) {
  const n = differences(d)
  return (
    <details className="home-schema-entity" open={n > 0 && n <= 12}>
      <summary>
        <strong>{d.entity}</strong>{' '}
        <span className="home-muted">
          {n === 0 && d.gaps.length === 0
            ? `same (${d.same} fields)`
            : [
                d.onlyA.length && `${d.onlyA.length} only in A`,
                d.onlyB.length && `${d.onlyB.length} only in B`,
                d.changed.length && `${d.changed.length} differ`,
                d.subtypesOnlyA.length + d.subtypesOnlyB.length && 'subtypes differ',
                d.gaps.length && 'partly unread',
                `${d.same} same`,
              ]
                .filter(Boolean)
                .join(' · ')}
        </span>
      </summary>
      {d.gaps.map((g) => (
        <p key={g} className="home-cell-error home-foot">
          {g}
        </p>
      ))}
      {d.unreadBoth.length > 0 && (
        <p className="home-muted home-foot">ALM would not give the {d.unreadBoth.join(' or ')} of this entity on either side, so they are not compared.</p>
      )}
      {(d.onlyA.length > 0 || d.onlyB.length > 0 || d.changed.length > 0) && (
        <table className="home-table home-diff">
          <thead>
            <tr>
              <th scope="col">Field</th>
              <th scope="col">Property</th>
              <th scope="col">A</th>
              <th scope="col">B</th>
            </tr>
          </thead>
          <tbody>
            {d.onlyA.map((f) => (
              <tr key={`a:${f.name}`}>
                <th scope="row">
                  {f.label} <span className="home-id">{f.name}</span>
                  {f.udf && <span className="home-tag">UDF</span>}
                </th>
                <td>field</td>
                <td>present</td>
                <td className="home-muted">missing</td>
              </tr>
            ))}
            {d.onlyB.map((f) => (
              <tr key={`b:${f.name}`}>
                <th scope="row">
                  {f.label} <span className="home-id">{f.name}</span>
                  {f.udf && <span className="home-tag">UDF</span>}
                </th>
                <td>field</td>
                <td className="home-muted">missing</td>
                <td>present</td>
              </tr>
            ))}
            {d.changed.flatMap((c) =>
              c.diffs.map((x, i) => (
                <tr key={`c:${c.name}:${x.prop}`}>
                  {i === 0 ? (
                    <th scope="row" rowSpan={c.diffs.length}>
                      {c.label} <span className="home-id">{c.name}</span>
                      {c.udf && <span className="home-tag">UDF</span>}
                    </th>
                  ) : null}
                  <td>{x.prop}</td>
                  <td>{x.a}</td>
                  <td>{x.b}</td>
                </tr>
              )),
            )}
          </tbody>
        </table>
      )}
      {(d.subtypesOnlyA.length > 0 || d.subtypesOnlyB.length > 0) && (
        <p className="home-foot">
          Subtypes only in A: {d.subtypesOnlyA.join(', ') || '—'} · only in B: {d.subtypesOnlyB.join(', ') || '—'}
        </p>
      )}
    </details>
  )
}

function ListSection({ d }: { d: ListDiff }) {
  const n = d.onlyA.length + d.onlyB.length + d.changed.length
  return (
    <details className="home-schema-entity" open={n > 0 && n <= 8}>
      <summary>
        <strong>Lookup lists</strong>{' '}
        <span className="home-muted">{d.gaps.length ? 'not compared' : n === 0 ? 'same' : `${n} differ`}</span>
      </summary>
      {d.gaps.map((g) => (
        <p key={g} className="home-cell-error home-foot">
          {g}
        </p>
      ))}
      {d.onlyA.length > 0 && <p className="home-foot">Only in A: {d.onlyA.join(', ')}</p>}
      {d.onlyB.length > 0 && <p className="home-foot">Only in B: {d.onlyB.join(', ')}</p>}
      {d.changed.length > 0 && (
        <table className="home-table home-diff">
          <thead>
            <tr>
              <th scope="col">List</th>
              <th scope="col">Values only in A</th>
              <th scope="col">Values only in B</th>
            </tr>
          </thead>
          <tbody>
            {d.changed.map((l) => (
              <tr key={l.name}>
                <th scope="row">{l.name}</th>
                <td className="home-ids">{l.onlyA.join(', ') || '—'}</td>
                <td className="home-ids">{l.onlyB.join(', ') || '—'}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </details>
  )
}
