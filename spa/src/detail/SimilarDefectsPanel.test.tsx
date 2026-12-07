import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { SimilarDefectsPanel } from './SimilarDefectsPanel.tsx'

/** #108: ALM's Find Similar Defects over the OTA sidecar (probe 59). */

function serve(status: number, body: unknown) {
  const calls: string[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      calls.push(url)
      return { ok: status === 200, status, json: async () => body }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('SimilarDefectsPanel', () => {
  it('searches only on request, at the chosen ratio, and lists matches in ALM’s order as links', async () => {
    const calls = serve(200, {
      ratio: 70,
      total: 2,
      items: [
        { id: '24', name: 'Login button dead', status: 'Open', severity: '2-Medium' },
        { id: '5', name: null, status: null, severity: null },
      ],
    })
    const onNavigate = vi.fn()
    render(<SimilarDefectsPanel project="D/P" defectId="4" onNavigate={onNavigate} />)
    expect(calls).toHaveLength(0)

    await userEvent.selectOptions(screen.getByRole('combobox'), '70')
    await userEvent.click(screen.getByRole('button', { name: 'Find similar defects' }))

    expect(calls).toEqual(['/api/similar-defects/4?project=D%2FP&ratio=70'])
    expect((await screen.findByRole('status')).textContent).toMatch(/2 defects are at least 70% similar/)
    const links = screen.getAllByRole('button').filter((b) => b.className === 'run-link')
    expect(links.map((b) => b.textContent)).toEqual(['Login button dead', 'Defect 5'])
    await userEvent.click(links[0])
    expect(onNavigate).toHaveBeenCalledWith({ entity: 'defect', collection: 'defects', id: '24', name: 'Login button dead' })
  })

  it('says when nothing matches, and when the list is cut', async () => {
    serve(200, { ratio: 50, total: 0, items: [] })
    render(<SimilarDefectsPanel project="D/P" defectId="4" onNavigate={() => {}} />)
    await userEvent.click(screen.getByRole('button', { name: 'Find similar defects' }))
    expect((await screen.findByRole('status')).textContent).toMatch(/No defect is at least 50% similar/)
    cleanup()

    serve(200, { ratio: 10, total: 70, items: [{ id: '1', name: 'A', status: 'Open', severity: null }] })
    render(<SimilarDefectsPanel project="D/P" defectId="4" onNavigate={() => {}} />)
    await userEvent.click(screen.getByRole('button', { name: 'Find similar defects' }))
    expect((await screen.findByRole('status')).textContent).toMatch(/70 defects are at least 10% similar — showing the first 1/)
  })

  it('a server without the sidecar says so plainly; an OTA error shows its detail', async () => {
    serve(503, { error: 'ota-sidecar-not-configured', detail: 'x' })
    render(<SimilarDefectsPanel project="D/P" defectId="4" onNavigate={() => {}} />)
    await userEvent.click(screen.getByRole('button', { name: 'Find similar defects' }))
    expect((await screen.findByRole('alert')).textContent).toMatch(/Windows add-on for ALM \(the OTA sidecar\)/)
    cleanup()

    serve(502, { error: 'ota-failed', detail: 'Defect does not exist' })
    render(<SimilarDefectsPanel project="D/P" defectId="4" onNavigate={() => {}} />)
    await userEvent.click(screen.getByRole('button', { name: 'Find similar defects' }))
    expect((await screen.findByRole('alert')).textContent).toMatch(/Defect does not exist/)
  })
})
