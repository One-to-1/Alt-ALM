import { describe, expect, it } from 'vitest'
import { memoForEditing, memoFromEditor, sanitizeMemo, sanitizePaste } from './richText.ts'

/**
 * The memo editor's round trip (P5): what goes into the editor, and what comes back out to ALM.
 *
 * The property that matters most is the one nobody would notice breaking: an image survives an edit. ALM
 * stores the image's absolute REST URL in the memo (probe 37); the read path never renders that URL, and an
 * editor that saved what it displayed would replace every diagram with a placeholder or with our own route.
 */

const ALM_SRC = 'https://alm.example/qcbin/rest/domains/D/projects/P/requirements/7/attachments/diagram.png'
const OURS = '/api/attachments/requirements/7/42/image?project=D%2FP'

function doc(body: string) {
  return `<html><body>${body}</body></html>`
}

describe('memoForEditing', () => {
  it("shows one of the record's images through our route, and keeps where it really lives", () => {
    const html = memoForEditing(doc(`<p>see <img src="${ALM_SRC}" alt="flow"></p>`), { 'diagram.png': OURS })
    expect(html).toContain(`src="${OURS.replace(/&/g, '&amp;')}"`)
    expect(html).toContain(`data-alm-src="${ALM_SRC}"`)
  })

  it('keeps an image it cannot show as an outlined image, not a chip - it is still part of the memo', () => {
    const html = memoForEditing(doc(`<img src="${ALM_SRC}">`), {})
    expect(html).toContain('<img')
    expect(html).toContain('memo-image-unresolved')
    expect(html).not.toMatch(/\ssrc=/)
  })

  it('still removes anything executable', () => {
    const html = memoForEditing(doc('<p onclick="x()">a</p><script>alert(1)</script><a href="javascript:x()">l</a>'))
    expect(html).not.toMatch(/onclick|<script|javascript:/i)
  })

  it('leaves links as ALM stored them - no target/rel injected, which a save would write back', () => {
    const html = memoForEditing(doc('<a href="https://example.org/spec">spec</a>'))
    expect(html).not.toContain('target=')
    // ...while the read path still opens links safely in a new tab.
    expect(sanitizeMemo(doc('<a href="https://example.org/spec">spec</a>')).html).toContain('target="_blank"')
  })
})

describe('memoFromEditor', () => {
  it('puts every image back at the source it came with, resolved or not', () => {
    for (const images of [{ 'diagram.png': OURS }, {}] as Record<string, string>[]) {
      const out = memoFromEditor(memoForEditing(doc(`<p>a <img src="${ALM_SRC}" alt="flow"> b</p>`), images))
      expect(out).toContain(`src="${ALM_SRC}"`)
      expect(out).not.toContain('/api/attachments')
      expect(out).not.toMatch(/data-alm-src|memo-image-unresolved/)
    }
  })

  it('an unchanged memo comes back unchanged through the pipeline, so nothing reads as a phantom edit', () => {
    const seed = memoForEditing(doc('<p><b>Given</b> a user</p><ul><li>one</li></ul>'))
    expect(memoFromEditor(seed)).toBe(memoFromEditor(memoFromEditor(seed)))
  })

  it('drops an image pointing at our own app that did not come from the memo', () => {
    expect(memoFromEditor(`<p>x <img src="${OURS}"></p>`)).not.toContain('<img')
  })

  it('keeps an inline data: image', () => {
    const png = 'data:image/png;base64,iVBORw0KGgo='
    expect(memoFromEditor(`<p><img src="${png}"></p>`)).toContain(png)
  })

  it('typed <<<param>>> is text, stored entity-encoded - the form ALM needs for a parameter token', () => {
    const box = document.createElement('div')
    box.textContent = 'enter <<<user>>> here'
    expect(memoFromEditor(box.innerHTML)).toContain('&lt;&lt;&lt;user&gt;&gt;&gt;')
  })

  it('an editor holding nothing visible is an empty memo, which clears the field', () => {
    expect(memoFromEditor('<p><br></p>')).toBe('')
    expect(memoFromEditor('   ')).toBe('')
  })

  it('re-sanitises the editor DOM: contentEditable is the browser’s HTML, not ours', () => {
    expect(memoFromEditor('<p>a</p><img src="x" onerror="alert(1)"><iframe src="//e"></iframe>')).not.toMatch(
      /onerror|iframe/i,
    )
  })
})

describe('sanitizePaste', () => {
  it('keeps formatting, drops scripts, and drops images that would load from another host', () => {
    const out = sanitizePaste('<b>bold</b><script>x()</script><img src="https://tracker.example/p.gif">')
    expect(out).toContain('<b>bold</b>')
    expect(out).not.toMatch(/script|tracker/)
  })

  it('keeps a pasted screenshot that carries its own bytes', () => {
    expect(sanitizePaste('<img src="data:image/png;base64,iVBORw0KGgo=">')).toContain('data:image/png')
  })
})
