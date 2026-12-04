import { describe, expect, it } from 'vitest'
import type { GridColumn, GridRow } from '../api/client.ts'
import { csvFileName, toCsv } from './csvExport.ts'

/** CSV export (user, 2026-12-04) - invented columns and rows. */

const col = (name: string, label: string, type = 'STRING'): GridColumn =>
  ({
    name, label, type, listId: 0, multiValue: false, onDetailsForm: true, riskGroup: false, groupable: false,
    writable: true, choiceSource: 'NONE',
  }) as unknown as GridColumn
const row = (id: string, values: Record<string, string[]>): GridRow =>
  ({ id, values, childCount: 0, error: null }) as unknown as GridRow

describe('toCsv', () => {
  it('labels as headers, quotes what needs quoting, CRLF lines', () => {
    const csv = toCsv([col('id', 'ID'), col('name', 'Name')], [row('1', { id: ['1'], name: ['a, "b"'] })])
    expect(csv).toBe('ID,Name\r\n1,"a, ""b"""\r\n')
  })

  it('a memo is its text, never its HTML; multi-values join with "; "', () => {
    const csv = toCsv(
      [col('description', 'Description', 'MEMO'), col('target-rel', 'Target Release')],
      [row('1', { description: ['<html><body><p>Hello <b>world</b></p></body></html>'], 'target-rel': ['3', '4'] })],
    )
    expect(csv.split('\r\n')[1]).toBe('Hello world,3; 4')
  })

  it('a value a spreadsheet would run as a formula is made text', () => {
    const csv = toCsv([col('name', 'Name')], [row('1', { name: ['=HYPERLINK("x")'] })])
    expect(csv.split('\r\n')[1]).toBe(`"'=HYPERLINK(""x"")"`)
  })

  it('the file name carries the module and time, no project', () => {
    expect(csvFileName('tests', new Date('2026-12-04T10:20:30Z'))).toBe('alt-alm-tests-2026-12-04-10-20-30.csv')
  })
})
