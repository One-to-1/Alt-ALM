import type { QualityFinding } from '../api/client.ts'

/** One line saying what a finding means, in the user's terms. */
export function describe(f: QualityFinding): string {
  const n = f.count
  const records = n === 1 ? 'record' : 'records'
  switch (f.kind) {
    case 'orphan':
      return `${n} ${f.collection} ${records}: ${f.field} points at a ${f.target === 'by second-endpoint-type' ? 'record' : f.target} that does not exist`
    case 'duplicate':
      return `${n} ${f.collection} ${records} ${n === 1 ? 'shares' : 'share'} a name with another${f.target ? ' under the same parent' : ''}`
    case 'empty-required':
      return `${n} ${f.collection} ${records} ${n === 1 ? 'leaves' : 'leave'} ${f.target ?? f.field} empty`
  }
}
