import { useEffect, useState } from 'react'
import { fetchDetail } from '../api/client.ts'
import { UNATTACHED_ID } from '../tree/unattached.ts'

/**
 * A folder id shown as the folder's name. ALM types a test's `parent-id` ("Subject") as a plain Number, so the field
 * read "1048" (polish pass, 2026-12-09). The id stays in the title; on any failure the id is all that is shown, which
 * is what the field held anyway.
 */
export function ParentName({ project, tree, id }: { project: string; tree: string; id: string }) {
  const [name, setName] = useState<string | null>(null)

  useEffect(() => {
    if (id === UNATTACHED_ID) return
    let live = true
    setName(null)
    fetchDetail(project, tree, id)
      .then((r) => {
        const n = r.rows[0]?.values.name?.[0]
        if (live && n) setName(n)
      })
      .catch(() => undefined)
    return () => {
      live = false
    }
  }, [project, tree, id])

  if (id === UNATTACHED_ID) return <span title={`id ${id}`}>Unattached</span>
  return <span title={`id ${id}`}>{name ?? id}</span>
}
