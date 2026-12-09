import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { RunPanel } from './RunPanel.tsx'
import { memoToLines, plainTextToMemo } from './richText.ts'
import { firstOpenStep, resultKeys } from './runnerKeys.ts'

/** Manual test execution (P3) — the write pattern probe 49 dictates. */

const STATUS = ['Blocked', 'Failed', 'N/A', 'No Run', 'Not Completed', 'Passed'].map((v) => ({ value: v, label: v }))

const row = (id: string, values: Record<string, string>) => ({
  id,
  values: Object.fromEntries(Object.entries(values).map(([k, v]) => [k, [v]])),
  childCount: 0,
  error: null,
})

type Call = { url: string; method: string; body: unknown }

function serve(opts: { runs?: ReturnType<typeof row>[] } = {}) {
  const calls: Call[] = []
  const runs = opts.runs ?? [row('26', { name: 'Fast_Run_12-1_22-22-42', status: 'Not Completed' })]
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET'
      calls.push({ url, method, body: init?.body ? JSON.parse(init.body as string) : undefined })
      let json: unknown = {}
      let status = 200
      if (url.startsWith('/api/grid/runs')) json = { collection: 'runs', writable: true, columns: [], rows: runs, page: {} }
      else if (url.startsWith('/api/grid/run-steps'))
        json = {
          collection: 'run-steps',
          writable: true,
          columns: [],
          rows: [
            row('1105', { name: 'Step 1', status: 'Passed', description: '<html><body>Do 1</body></html>',
              expected: '<html><body>Result 1</body></html>', actual: '<html><body>as expected</body></html>' }),
            row('1106', { name: 'Step 2', status: 'No Run', description: '<html><body>Do 2</body></html>',
              expected: '', actual: '' }),
          ],
          page: {},
        }
      else if (url.startsWith('/api/choices/')) json = { status: STATUS }
      else if (method === 'POST' && url.includes('/runs')) {
        json = { outcome: 'COMMITTED', id: '27' }
        status = 201
      } else if (method === 'PUT') json = { outcome: 'COMMITTED', id: '1' }
      return { ok: true, status, json: async () => json }
    }),
  )
  return calls
}

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe('RunPanel', () => {
  it('shows the latest run, its steps as plain text, and how many are recorded', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    expect(screen.getByText('1 of 2 steps recorded')).toBeTruthy()
    expect(screen.getByText('Do 1')).toBeTruthy()
    expect(calls[0].url).toContain('filter=testcycl-id%3A12')
    expect(calls[0].url).toContain('desc=true')
  })

  it('a step result is a PUT on that run-step, never a write to the instance', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    await userEvent.selectOptions(await screen.findByLabelText('Status of Step 2'), 'Failed')
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true))
    const put = calls.find((c) => c.method === 'PUT')!
    expect(put.url).toContain('/api/records/run-steps/1106')
    expect(put.body).toMatchObject({ fields: { status: 'Failed' } })
    expect(calls.some((c) => c.url.includes('/test-instances/') && c.method !== 'GET')).toBe(false)
  })

  it('the verdict is a PUT on the RUN, so it creates no second run', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    await userEvent.selectOptions(await screen.findByLabelText('Run status'), 'Passed')
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true))
    expect(calls.find((c) => c.method === 'PUT')!.url).toContain('/api/records/runs/26')
    expect(calls.some((c) => c.method === 'POST')).toBe(false)
  })

  it('an actual result is saved as an HTML memo, line breaks kept', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    const box = await screen.findByLabelText('Actual result of Step 2')
    await userEvent.type(box, 'line one{Enter}line <two>')
    await userEvent.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true))
    expect(calls.find((c) => c.method === 'PUT')!.body).toMatchObject({
      fields: { actual: '<html><body>line one<br>line &lt;two&gt;</body></html>' },
    })
  })

  it('Start run is one POST on the instance, then the panel reloads', async () => {
    const calls = serve({ runs: [] })
    const onChanged = vi.fn()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={onChanged} />)
    await screen.findByText('This test instance has not been run yet.')
    await userEvent.click(screen.getByRole('button', { name: 'Start run' }))
    await waitFor(() => expect(onChanged).toHaveBeenCalled())
    const posts = calls.filter((c) => c.method === 'POST')
    expect(posts).toHaveLength(1)
    expect(posts[0].url).toContain('/api/records/test-instances/12/runs')
  })

  it('on a run, it works on that run and offers no Start button', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="runs" entityId="26" writable onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    expect(calls[0].url).toContain('filter=id%3A26')
    expect(screen.queryByRole('button', { name: /Start/ })).toBeNull()
  })

  it('read-only: no controls, statuses in words', async () => {
    serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable={false} onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    expect(screen.queryByRole('combobox')).toBeNull()
    expect(screen.queryByRole('textbox')).toBeNull()
    expect(screen.getAllByText('Passed').length).toBeGreaterThan(0)
  })
})

describe('the keyboard runner (matrix #93)', () => {
  const step = (name: string) => screen.getByRole('listitem', { name: new RegExp(`^${name}:`) })

  it('the tab stop starts on the first step without a result; F records Failed on it', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    expect(step('Step 1').tabIndex).toBe(-1)
    expect(step('Step 2').tabIndex).toBe(0)
    step('Step 2').focus()
    await userEvent.keyboard('f')
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true))
    const put = calls.find((c) => c.method === 'PUT')!
    expect(put.url).toContain('/api/records/run-steps/1106')
    expect(put.body).toMatchObject({ fields: { status: 'Failed' } })
  })

  it('arrows move between steps; P records Passed and moves on to the next step', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    step('Step 2').focus()
    await userEvent.keyboard('{ArrowUp}')
    expect(document.activeElement).toBe(step('Step 1'))
    await userEvent.keyboard('p')
    await waitFor(() => expect(document.activeElement).toBe(step('Step 2')))
    expect(calls.find((c) => c.method === 'PUT')!.url).toContain('/api/records/run-steps/1105')
  })

  it('a key typed in the actual-result box is text, not a result; A goes to that box', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    step('Step 2').focus()
    await userEvent.keyboard('a')
    const box = screen.getByLabelText('Actual result of Step 2')
    expect(document.activeElement).toBe(box)
    await userEvent.keyboard('pf')
    expect((box as HTMLTextAreaElement).value).toBe('pf')
    expect(calls.some((c) => c.method === 'PUT')).toBe(false)
  })

  it("ALM's own Ctrl+Alt+P passes the step even while typing its result", async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    screen.getByLabelText('Actual result of Step 2').focus()
    await userEvent.keyboard('{Control>}{Alt>}p{/Alt}{/Control}')
    await waitFor(() => expect(calls.some((c) => c.method === 'PUT')).toBe(true))
    const put = calls.find((c) => c.method === 'PUT')!
    expect(put.url).toContain('/api/records/run-steps/1106')
    expect(put.body).toMatchObject({ fields: { status: 'Passed' } })
  })

  it('read-only: arrows still move, result keys do nothing and are not offered', async () => {
    const calls = serve()
    render(<RunPanel project="D/P" collection="test-instances" entityId="12" writable={false} onChanged={() => {}} />)
    await screen.findByText('Fast_Run_12-1_22-22-42')
    expect(screen.getByText(/On a step:/).textContent).not.toContain('Passed')
    step('Step 2').focus()
    await userEvent.keyboard('p{ArrowUp}')
    expect(document.activeElement).toBe(step('Step 1'))
    expect(calls.some((c) => c.method === 'PUT')).toBe(false)
  })

  it("keys exist only for statuses the project's list has; focus starts at the first open step", () => {
    const custom = [{ value: 'Passed', label: 'Passed' }, { value: 'Fail', label: 'Failed' }, { value: 'Skipped', label: 'Skipped' }]
    expect(resultKeys(custom).map((k) => [k.key, k.choice.value])).toEqual([['p', 'Passed'], ['f', 'Fail']])
    expect(firstOpenStep(['Passed', 'No Run', ''])).toBe(1)
    expect(firstOpenStep(['Passed', 'Failed'])).toBe(0)
  })
})

describe('plainTextToMemo', () => {
  it('escapes markup, keeps line breaks as <br>, and empties to an empty string', () => {
    expect(plainTextToMemo('a & b\r\n<c>')).toBe('<html><body>a &amp; b<br>&lt;c&gt;</body></html>')
    expect(plainTextToMemo('   ')).toBe('')
  })
})

describe('memoToLines', () => {
  it('round-trips plainTextToMemo, including ALM’s re-serialised form', () => {
    expect(memoToLines(plainTextToMemo('one\ntwo <3>'))).toBe('one\ntwo <3>')
    expect(memoToLines('<html><body>\nError banner shown\n<br />\ninstead of the result\n</body></html>'))
      .toBe('Error banner shown\ninstead of the result')
    expect(memoToLines('<html><body><p>a</p><p>b</p></body></html>')).toBe('a\nb')
    expect(memoToLines('<html><body><script>x</script>ok</body></html>')).toBe('ok')
    expect(memoToLines('')).toBe('')
  })
})
