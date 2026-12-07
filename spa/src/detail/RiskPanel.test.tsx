import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { RiskPanel, resetRiskKinds } from './RiskPanel.tsx'

/** The requirement's Risk Analysis tab (#17-19). */

const KINDS = { '1': 'analysis', '3': 'assessment', '0': 'none' }

const ANALYSIS = {
  requirementId: '10',
  available: true,
  unavailableReason: null,
  policySource: 'probe 12 (captured 2026-08-13)',
  timeUnits: 'Hours',
  result: {
    rows: [
      { id: '11', name: 'Login', status: 'ANALYZED', risk: 'B', functionalComplexity: '2', testingLevel: '2-Partial',
        testingHours: 10, exactHours: 9.9, custom: false, note: null },
      { id: '12', name: 'Logout', status: 'NOT_ASSESSED', risk: null, functionalComplexity: null, testingLevel: null,
        testingHours: null, exactHours: null, custom: false, note: 'No Failure Probability' },
    ],
    analyzed: 1, excluded: 0, notAssessed: 1, requiredTestingHours: 10, requiredDevelopmentHours: 0,
  },
}

type Call = { url: string; method: string; body: unknown }

function serve(extra: (url: string, method: string) => unknown = () => undefined) {
  const calls: Call[] = []
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET'
      calls.push({ url, method, body: init?.body ? JSON.parse(init.body as string) : undefined })
      let json: unknown = extra(url, method)
      if (json === undefined) {
        if (url.startsWith('/api/rbt/requirement-kinds')) json = KINDS
        else if (url.startsWith('/api/choices/')) json = {
          'rbt-custom-bsns-impact': [{ value: 'A', label: 'A' }, { value: 'B', label: 'B' }, { value: 'C', label: 'C' }],
          'rbt-custom-testing-level': [{ value: '1-Full', label: '1-Full' }, { value: '3-Basic', label: '3-Basic' }],
        }
        else if (url.startsWith('/api/records/requirements/') && method === 'PUT') json = { outcome: 'COMMITTED', id: '11' }
        else json = {}
      }
      return { ok: true, status: 200, json: async () => json }
    }),
  )
  return calls
}

const ASSESSED = {
  'type-id': ['3'],
  'rbt-effective-bsns-impact': ['B'], 'rbt-bsns-impact': ['B'], 'rbt-use-custom-bsns-impact': ['N'],
  'rbt-effective-fail-prob': ['1'], 'rbt-use-custom-fail-prob': ['Y'], 'rbt-custom-fail-prob': ['1'],
  'rbt-effective-risk': ['A'],
  'rbt-testing-level': ['2-Partial'], 'rbt-testing-hours': ['10'], 'rbt-last-analysis-date': ['2026-12-01'],
  'rbt-analysis-parent-req-id': ['10'],
}

beforeEach(() => resetRiskKinds())
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('RiskPanel', () => {
  it('an assessment requirement shows each effective value and where it came from, and the last analysis', async () => {
    serve()
    render(<RiskPanel project="D/P" entityId="11" typeId="3" values={ASSESSED} writable onChanged={() => {}} fallback={null} />)
    await screen.findByText('Risk assessment')
    const text = document.body.textContent ?? ''
    expect(text).toContain('Bcalculated')
    expect(text).toContain('1set manually')
    expect(text).toContain('2-Partial')
    expect(text).toContain('#10')
  })

  it('saving an override writes only what changed, with the shown values as baselines, then re-reads', async () => {
    const calls = serve()
    const onChanged = vi.fn()
    render(<RiskPanel project="D/P" entityId="11" typeId="3" values={ASSESSED} writable onChanged={onChanged} fallback={null} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Edit risk…' }))
    await screen.findByRole('option', { name: 'Set manually: A' })
    await userEvent.selectOptions(screen.getByRole('combobox', { name: 'Business Criticality' }), 'A')
    await userEvent.click(screen.getByRole('button', { name: 'Save' }))

    const put = calls.find((c) => c.method === 'PUT')!
    expect(put.url).toBe('/api/records/requirements/11?project=D%2FP')
    expect(put.body).toEqual({
      fields: { 'rbt-use-custom-bsns-impact': 'Y', 'rbt-custom-bsns-impact': 'A' },
      expectedValues: { 'rbt-use-custom-bsns-impact': ['N'], 'rbt-custom-bsns-impact': [] },
    })
    expect(onChanged).toHaveBeenCalled()
  })

  it('refuses decimal hours before ALM can: it stores them as whole numbers', async () => {
    serve()
    render(<RiskPanel project="D/P" entityId="11" typeId="3" values={ASSESSED} writable onChanged={() => {}} fallback={null} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Edit risk…' }))
    await userEvent.type(screen.getByRole('textbox', { name: /Estimated development time/ }), '2.5')
    expect(screen.getByText('ALM stores hours as whole numbers.')).toBeTruthy()
    expect((screen.getByRole('button', { name: 'Save' }) as HTMLButtonElement).disabled).toBe(true)
  })

  it('an analysis requirement analyzes on request, shows each row and the total, and applies', async () => {
    const calls = serve((url, method) => {
      if (url.startsWith('/api/rbt/requirements/10/analysis')) return ANALYSIS
      if (url.startsWith('/api/records/requirements/10/rbt-analysis') && method === 'POST') {
        return { analysis: ANALYSIS, writes: [{ id: '11', outcome: 'COMMITTED', detail: null }, { id: '10', outcome: 'COMMITTED', detail: null }] }
      }
      return undefined
    })
    const onChanged = vi.fn()
    render(<RiskPanel project="D/P" entityId="10" typeId="1" values={{ 'type-id': ['1'] }} writable onChanged={onChanged} fallback={null} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Analyze' }))

    expect((await screen.findByText(/1 analyzed/)).textContent).toContain('10 hours')
    expect(screen.getByRole('table').textContent).toContain('No Failure Probability')
    expect(screen.getByTitle('Exactly 9.9 h; ALM stores whole hours').textContent).toBe('10')
    expect(calls.some((c) => c.method === 'POST')).toBe(false)

    await userEvent.click(screen.getByRole('button', { name: 'Apply to 1 requirement' }))
    expect(calls.find((c) => c.method === 'POST')!.url).toBe('/api/records/requirements/10/rbt-analysis?project=D%2FP')
    expect((await screen.findByText(/Saved on 2 of 2 records/)).textContent).not.toContain('Not saved')
    expect(onChanged).toHaveBeenCalled()
  })

  it('says why when there is no analysis, and offers no Apply', async () => {
    serve((url) =>
      url.startsWith('/api/rbt/requirements/10/analysis')
        ? { ...ANALYSIS, available: false, unavailableReason: 'This project’s risk-analysis policy has not been exported yet.', result: null }
        : undefined,
    )
    render(<RiskPanel project="D/P" entityId="10" typeId="1" values={{}} writable onChanged={() => {}} fallback={null} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Analyze' }))
    await screen.findByText(/has not been exported yet/)
    expect(screen.queryByRole('button', { name: /Apply/ })).toBeNull()
  })

  it('with no policy, reads it from ALM through the OTA sidecar, then analyzes again', async () => {
    let refreshed = false
    const calls = serve((url, method) => {
      if (url.startsWith('/api/rbt/policy/refresh') && method === 'POST') {
        refreshed = true
        return { format: 'alt-alm.rbt-policy/1' }
      }
      if (url.startsWith('/api/rbt/requirements/10/analysis')) {
        return refreshed
          ? ANALYSIS
          : { ...ANALYSIS, available: false, policySource: null, unavailableReason: 'not exported yet', result: null }
      }
      return undefined
    })
    render(<RiskPanel project="D/P" entityId="10" typeId="1" values={{}} writable onChanged={() => {}} fallback={null} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Analyze' }))
    await userEvent.click(await screen.findByRole('button', { name: 'Read policy from ALM' }))
    await screen.findByText(/1 analyzed/)
    expect(calls.some((c) => c.method === 'POST' && c.url === '/api/rbt/policy/refresh?project=D%2FP')).toBe(true)
    expect(screen.queryByRole('button', { name: 'Read policy from ALM' })).toBeNull()
  })

  it('says plainly when this server has no OTA sidecar', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        if (url.startsWith('/api/rbt/policy/refresh')) {
          return { ok: false, status: 503, json: async () => ({ error: 'ota-sidecar-not-configured' }) }
        }
        const json = url.startsWith('/api/rbt/requirement-kinds')
          ? KINDS
          : { ...ANALYSIS, available: false, policySource: null, unavailableReason: 'not exported yet', result: null }
        return { ok: true, status: 200, json: async () => json }
      }),
    )
    render(<RiskPanel project="D/P" entityId="10" typeId="1" values={{}} writable onChanged={() => {}} fallback={null} />)
    await userEvent.click(await screen.findByRole('button', { name: 'Analyze' }))
    await userEvent.click(await screen.findByRole('button', { name: 'Read policy from ALM' }))
    expect((await screen.findByRole('alert')).textContent).toMatch(/Windows add-on for ALM \(the OTA sidecar\)/)
  })

  it('a type that takes no part in risk analysis keeps the plain field list', async () => {
    serve()
    render(<RiskPanel project="D/P" entityId="5" typeId="0" values={{}} writable onChanged={() => {}} fallback={<p>FIELDS</p>} />)
    await screen.findByText('FIELDS')
    expect(screen.getByText(/takes no part in risk analysis/)).toBeTruthy()
  })
})
