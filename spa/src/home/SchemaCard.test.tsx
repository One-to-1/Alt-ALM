import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import type { SchemaField, SchemaSnapshot } from '../api/client.ts'
import { SchemaCard } from './SchemaCard.tsx'
import { diffEntity, diffLists, diffSchemas, differences, parseSchemaFile, toSchemaFile } from './schema.ts'

/** Schema drift (P7b #4) - invented projects, fields and lists. */

function f(name: string, over: Partial<SchemaField> = {}): SchemaField {
  return {
    name, label: name.toUpperCase(), type: 'STRING', required: false, editable: true, system: false, virtual: false,
    multiValue: false, size: 255, list: null, references: null, udf: name.startsWith('user-'), ...over,
  }
}

function snap(project: string, fields: SchemaField[], lists: { name: string; values: string[] }[] = [],
  subtypes: string[] | null = []): SchemaSnapshot {
  return { project, readAt: '2026-12-04T00:00:00Z', entities: [{ entity: 'defect', fields, subtypes, errors: {} }], lists, listsError: null }
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('schema diff', () => {
  it('fields only on one side, property differences, and the same ones counted', () => {
    const a = snap('D/A', [f('name'), f('severity', { list: 'Severity', required: true }), f('user-01', { label: 'Customer' })])
    const b = snap('D/B', [f('name'), f('severity', { list: 'Severity' }), f('user-02')])
    const d = diffEntity(a.entities[0], b.entities[0], 'defect')
    expect(d.same).toBe(1)
    expect(d.onlyA.map((x) => x.name)).toEqual(['user-01'])
    expect(d.onlyB.map((x) => x.name)).toEqual(['user-02'])
    expect(d.changed).toEqual([{ name: 'severity', label: 'SEVERITY', udf: false, diffs: [{ prop: 'Required', a: 'yes', b: 'no' }] }])
    expect(differences(d)).toBe(3)
  })

  it('⚠️ an unread side is a gap, not every field "only in" the other', () => {
    const a = snap('D/A', [f('name')])
    const b: SchemaSnapshot = { ...snap('D/B', []), entities: [{ entity: 'defect', fields: null, subtypes: null, errors: { fields: 'HTTP 500' } }] }
    const d = diffEntity(a.entities[0], b.entities[0], 'defect')
    expect(d.onlyA).toEqual([])
    expect(d.gaps).toEqual(['B: fields not read (HTTP 500)'])
  })

  it('a part neither side could read is noted quietly, not raised as a gap', () => {
    const unread = { entity: 'defect', fields: [f('name')], subtypes: null, errors: { subtypes: 'HTTP 500' } }
    const d = diffEntity(unread, { ...unread }, 'defect')
    expect(d.gaps).toEqual([])
    expect(d.unreadBoth).toEqual(['subtypes'])
  })

  it('lists are matched by name and compared by value', () => {
    const d = diffLists(
      snap('D/A', [], [{ name: 'Severity', values: ['Low', 'High'] }, { name: 'Only A', values: [] }]),
      snap('D/B', [], [{ name: 'Severity', values: ['Low', 'Urgent'] }]),
    )
    expect(d.onlyA).toEqual(['Only A'])
    expect(d.changed).toEqual([{ name: 'Severity', onlyA: ['High'], onlyB: ['Urgent'] }])
  })

  it('subtypes compare by name', () => {
    const d = diffSchemas(snap('D/A', [], [], ['Folder', 'Business']), snap('D/B', [], [], ['Folder', 'Testing']))
    expect(d.entities[0].subtypesOnlyA).toEqual(['Business'])
    expect(d.entities[0].subtypesOnlyB).toEqual(['Testing'])
  })

  it('round-trips its export and refuses other files', () => {
    const file = toSchemaFile(snap('D/A', [f('name')]))
    expect(parseSchemaFile(JSON.stringify(file)).schema.project).toBe('D/A')
    expect(() => parseSchemaFile('{"kind":"alt-alm-census","version":1}')).toThrow(/not an Alt-ALM schema/)
  })
})

describe('SchemaCard', () => {
  it('compares two enrolled projects and says how many things differ', async () => {
    const bodies: Record<string, SchemaSnapshot> = {
      'D/A': snap('D/A', [f('name'), f('user-01', { label: 'Customer' })]),
      'D/B': snap('D/B', [f('name')]),
    }
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        const p = new URL(url, 'http://x').searchParams.get('project') ?? ''
        return { ok: true, status: 200, json: async () => bodies[p] }
      }),
    )
    render(
      <SchemaCard
        projects={[
          { domain: 'D', project: 'A', writable: true },
          { domain: 'D', project: 'B', writable: true },
        ]}
        current="D/A"
      />,
    )
    await userEvent.click(screen.getByRole('button', { name: 'Compare' }))
    expect(await screen.findByText(/1 field and subtype difference and 0 lookup-list differences/)).toBeTruthy()
    expect(screen.getByText('UDF')).toBeTruthy()
  })
})
