import { useState } from 'react'
import type { KeyStatus } from '../api/client.ts'
import { ApiError, fetchKeyStatus, rotateKey } from '../api/client.ts'

/**
 * Changing the ALM API key the server uses (P7c). User, 2026-12-09: anyone may change it, nobody can read the old one -
 * so the secret is typed into a password field, nothing about the current key is ever shown, and the form forgets what
 * was typed as soon as the key is saved.
 *
 * The server logs in with the new key before it saves it: a key ALM refuses changes nothing.
 */
export function KeyChange({ onRotated }: { onRotated: () => void }) {
  const [status, setStatus] = useState<KeyStatus | null>(null)
  const [statusError, setStatusError] = useState(false)
  const [clientId, setClientId] = useState('')
  const [secret, setSecret] = useState('')
  const [busy, setBusy] = useState(false)
  const [note, setNote] = useState<{ tone: 'ok' | 'error'; text: string } | null>(null)

  async function open() {
    if (status || statusError) return
    try {
      setStatus(await fetchKeyStatus())
    } catch {
      setStatusError(true)
    }
  }

  async function save(e: React.FormEvent) {
    e.preventDefault()
    if (!clientId.trim() || !secret) return
    setBusy(true)
    setNote(null)
    try {
      const r = await rotateKey(clientId.trim(), secret)
      setClientId('')
      setSecret('')
      setStatus((s) => (s ? { ...s, changedAt: r.changedAt } : s))
      setNote({ tone: 'ok', text: 'ALM accepted the new key, and the server now uses it.' })
      onRotated()
    } catch (err) {
      // The secret stays typed on a refusal, so a mistyped character can be fixed; it is never sent anywhere else.
      setNote({ tone: 'error', text: err instanceof ApiError ? (err.detail ?? err.message) : 'The key was not changed.' })
    } finally {
      setBusy(false)
    }
  }

  const fromProperties = status?.source === 'properties'

  return (
    <details className="home-key" onToggle={(e) => (e.currentTarget.open ? void open() : undefined)}>
      <summary>Change the ALM API key…</summary>
      <p className="home-muted">
        {fromProperties
          ? 'This server takes its key from its properties file, so it can only be changed there.'
          : status?.changedAt
            ? `Last changed ${new Date(status.changedAt).toLocaleString()}. `
            : ''}
        {!fromProperties &&
          'Anyone on this network can change the key; nobody can read it back. ALM is asked to accept the new key first - if it refuses, nothing changes.'}
      </p>
      {!fromProperties && (
        <form className="home-key-form" onSubmit={(e) => void save(e)}>
          <label>
            Client ID
            <input
              value={clientId}
              onChange={(e) => setClientId(e.target.value)}
              autoComplete="off"
              spellCheck={false}
              disabled={busy}
            />
          </label>
          <label>
            Secret
            <input
              type="password"
              value={secret}
              onChange={(e) => setSecret(e.target.value)}
              autoComplete="new-password"
              disabled={busy}
            />
          </label>
          <button type="submit" className="btn btn-primary" disabled={busy || !clientId.trim() || !secret}>
            {busy ? 'Testing with ALM…' : 'Test and save'}
          </button>
        </form>
      )}
      {note && (
        <p className={`home-note${note.tone === 'error' ? ' home-note-error' : ''}`} role="status">
          {note.text}
        </p>
      )}
    </details>
  )
}
