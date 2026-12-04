import type { SchemaEntity, SchemaField, SchemaSnapshot } from '../api/client.ts'

/** The field properties a migration or an integration mapping breaks on, with how to say each. */
export const COMPARED: { key: keyof SchemaField; label: string }[] = [
  { key: 'label', label: 'Label' },
  { key: 'type', label: 'Type' },
  { key: 'required', label: 'Required' },
  { key: 'size', label: 'Size' },
  { key: 'list', label: 'List' },
  { key: 'multiValue', label: 'Multi-value' },
  { key: 'references', label: 'References' },
]

export interface FieldChange {
  name: string
  label: string
  udf: boolean
  diffs: { prop: string; a: string; b: string }[]
}

export interface EntityDiff {
  entity: string
  onlyA: SchemaField[]
  onlyB: SchemaField[]
  changed: FieldChange[]
  same: number
  subtypesOnlyA: string[]
  subtypesOnlyB: string[]
  /** Parts one side could not read: compared as unknown, never as "missing". */
  gaps: string[]
  /**
   * Parts NEITHER side could read - nothing to compare, and nothing to alarm about: six entities' subtypes endpoint
   * fails in every enrolled project (live, 2026-12-04), so flagging it red on every comparison would be noise.
   */
  unreadBoth: string[]
}

export interface ListDiff {
  onlyA: string[]
  onlyB: string[]
  changed: { name: string; onlyA: string[]; onlyB: string[] }[]
  gaps: string[]
}

const show = (v: unknown) => (v === null || v === undefined || v === '' ? '—' : typeof v === 'boolean' ? (v ? 'yes' : 'no') : String(v))

function byName<T extends { name: string }>(xs: T[]): Map<string, T> {
  return new Map(xs.map((x) => [x.name, x]))
}

export function diffEntity(a: SchemaEntity | undefined, b: SchemaEntity | undefined, entity: string): EntityDiff {
  const gaps: string[] = []
  const both = Object.keys(a?.errors ?? {}).filter((part) => part in (b?.errors ?? {}))
  const side = (s: SchemaEntity | undefined, who: string) => {
    if (!s) gaps.push(`${who} has no ${entity} entity in the snapshot`)
    else
      for (const [part, msg] of Object.entries(s.errors ?? {}))
        if (!both.includes(part)) gaps.push(`${who}: ${part} not read (${msg})`)
  }
  side(a, 'A')
  side(b, 'B')
  const out: EntityDiff = {
    entity, onlyA: [], onlyB: [], changed: [], same: 0, subtypesOnlyA: [], subtypesOnlyB: [], gaps, unreadBoth: both,
  }
  if (a?.fields && b?.fields) {
    const fa = byName(a.fields)
    const fb = byName(b.fields)
    for (const f of a.fields) {
      const g = fb.get(f.name)
      if (!g) {
        out.onlyA.push(f)
        continue
      }
      const diffs = COMPARED.filter((c) => show(f[c.key]) !== show(g[c.key])).map((c) => ({
        prop: c.label,
        a: show(f[c.key]),
        b: show(g[c.key]),
      }))
      if (diffs.length) out.changed.push({ name: f.name, label: f.label, udf: f.udf || g.udf, diffs })
      else out.same++
    }
    out.onlyB = b.fields.filter((f) => !fa.has(f.name))
  }
  if (a?.subtypes && b?.subtypes) {
    const sb = new Set(b.subtypes)
    const sa = new Set(a.subtypes)
    out.subtypesOnlyA = a.subtypes.filter((s) => !sb.has(s))
    out.subtypesOnlyB = b.subtypes.filter((s) => !sa.has(s))
  }
  return out
}

export function diffLists(a: SchemaSnapshot, b: SchemaSnapshot): ListDiff {
  const gaps = [a.listsError && `A: lists not read (${a.listsError})`, b.listsError && `B: lists not read (${b.listsError})`]
    .filter((g): g is string => !!g)
  if (gaps.length) return { onlyA: [], onlyB: [], changed: [], gaps }
  const la = byName(a.lists)
  const lb = byName(b.lists)
  const changed: ListDiff['changed'] = []
  for (const l of a.lists) {
    const m = lb.get(l.name)
    if (!m) continue
    const vb = new Set(m.values)
    const va = new Set(l.values)
    const onlyA = l.values.filter((v) => !vb.has(v))
    const onlyB = m.values.filter((v) => !va.has(v))
    if (onlyA.length || onlyB.length) changed.push({ name: l.name, onlyA, onlyB })
  }
  return {
    onlyA: a.lists.filter((l) => !lb.has(l.name)).map((l) => l.name),
    onlyB: b.lists.filter((l) => !la.has(l.name)).map((l) => l.name),
    changed,
    gaps,
  }
}

export function diffSchemas(a: SchemaSnapshot, b: SchemaSnapshot): { entities: EntityDiff[]; lists: ListDiff } {
  const ea = new Map(a.entities.map((e) => [e.entity, e]))
  const eb = new Map(b.entities.map((e) => [e.entity, e]))
  const names = [...new Set([...ea.keys(), ...eb.keys()])]
  return { entities: names.map((n) => diffEntity(ea.get(n), eb.get(n), n)), lists: diffLists(a, b) }
}

export function differences(d: EntityDiff): number {
  return d.onlyA.length + d.onlyB.length + d.changed.length + d.subtypesOnlyA.length + d.subtypesOnlyB.length
}

/** A schema export, and the only shape "compare with a file" accepts. */
export interface SchemaFile {
  kind: 'alt-alm-schema'
  version: 1
  exportedAt: string
  schema: SchemaSnapshot
}

export function toSchemaFile(schema: SchemaSnapshot, now: Date = new Date()): SchemaFile {
  return { kind: 'alt-alm-schema', version: 1, exportedAt: now.toISOString(), schema }
}

export function parseSchemaFile(text: string): SchemaFile {
  let data: unknown
  try {
    data = JSON.parse(text)
  } catch {
    throw new Error('That file is not JSON.')
  }
  const f = data as Partial<SchemaFile>
  if (!f || f.kind !== 'alt-alm-schema') throw new Error('That file is not an Alt-ALM schema export.')
  if (f.version !== 1) throw new Error(`That schema file is version ${String(f.version)}; this page reads version 1.`)
  if (!f.schema || !Array.isArray(f.schema.entities) || !Array.isArray(f.schema.lists)) {
    throw new Error('That schema file holds no schema.')
  }
  return { kind: 'alt-alm-schema', version: 1, exportedAt: String(f.exportedAt ?? ''), schema: f.schema }
}
