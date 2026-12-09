import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { UnattachedNote } from './UnattachedNote.tsx'
import { isUnattached, unattachedRow } from './unattached.ts'

afterEach(cleanup)

describe('Unattached (probe 73)', () => {
  it('says what it is and lists what it holds on request', async () => {
    const onList = vi.fn()
    render(<UnattachedNote collection="test-folders" onList={onList} />)
    expect(screen.getByText(/keeps tests here when their folder was deleted/)).toBeTruthy()
    await userEvent.click(screen.getByRole('button', { name: 'List the unattached tests' }))
    expect(onList).toHaveBeenCalledTimes(1)
  })

  it('is -2 in the two folder trees only', () => {
    expect(isUnattached('test-folders', '-2')).toBe(true)
    expect(isUnattached('test-set-folders', '-2')).toBe(true)
    expect(isUnattached('requirements', '-2')).toBe(false)
    expect(isUnattached('test-folders', '2')).toBe(false)
    expect(isUnattached(undefined, '-2')).toBe(false)
    expect(unattachedRow('requirements', '0')).toBeNull()
    expect(unattachedRow('test-set-folders', '0')).toMatchObject({ id: '-2', parentId: '0', hasChildren: true })
  })
})
