import { useEffect, useRef, type ReactNode } from 'react'
import { ApiError, type Draft, type Status } from './api'
import { signIn } from './auth'

export function login() {
  void signIn().catch(() => { window.location.reload() })
}

export function Problem({ error, retry }: { error: unknown; retry?: () => void }) {
  const message = error instanceof ApiError ? error.message : 'Could not reach Supplyguard. Try again.'
  return <div className="form-error" role="alert">
    <p>{message}</p>
    {error instanceof ApiError && error.fields && <ul>{Object.entries(error.fields).map(([field, detail]) =>
      <li key={field}>{({ contactEmail: 'Contact email', name: 'Supplier name', country: 'Country code' } as Record<string, string>)[field] ?? field}: {detail}</li>)}</ul>}
    {error instanceof ApiError && error.status === 401
      ? <button className="button secondary" onClick={login}>Sign in</button>
      : retry && <button className="button secondary" onClick={retry}>Try again</button>}
  </div>
}

export function Loading({ children }: { children: ReactNode }) {
  return <div className="card supplier-message" role="status">{children}</div>
}

export function StatusPill({ status }: { status: Status }) {
  return <span className={'supplier-status ' + status.toLowerCase()}>{status === 'ACTIVE' ? 'Active' : 'Inactive'}</span>
}

export function SupplierFields({ draft, change, fields }: {
  draft: Draft
  change: (draft: Draft) => void
  fields: Array<keyof Draft>
}) {
  return <>
    {fields.includes('name') && <label>Supplier name
      <input required maxLength={160} pattern={'.*\\S.*'} value={draft.name} onChange={event => change({ ...draft, name: event.target.value })} />
    </label>}
    {fields.includes('country') && <label>Country code
      <input required maxLength={2} pattern="[A-Z]{2}" autoCapitalize="characters" aria-describedby="country-hint"
        value={draft.country} onChange={event => change({ ...draft, country: event.target.value.toUpperCase() })} />
      <span id="country-hint">Use two letters, such as US, GB, or IN.</span>
    </label>}
    {fields.includes('contactEmail') && <label>Contact email
      <input required type="email" maxLength={254} autoComplete="off" value={draft.contactEmail} onChange={event => change({ ...draft, contactEmail: event.target.value })} />
    </label>}
  </>
}

export function Dialog({ title, close, children }: { title: string; close: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    const previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
    dialog.showModal()
    const focusable = () => Array.from(dialog.querySelectorAll<HTMLElement>(
      'a[href],button:not([disabled]),input:not([disabled]),select:not([disabled]),textarea:not([disabled]),[tabindex]:not([tabindex="-1"])',
    )).filter(element => element.getClientRects().length > 0 && getComputedStyle(element).visibility !== 'hidden')
    const first = focusable()[0]
    ;(first ?? dialog).focus()
    const trapFocus = (event: KeyboardEvent) => {
      if (event.key !== 'Tab') return
      const elements = focusable()
      const start = elements[0]
      const end = elements[elements.length - 1]
      if (!start || !end) {
        event.preventDefault()
        dialog.focus()
      } else if (event.shiftKey && (document.activeElement === start || !dialog.contains(document.activeElement))) {
        event.preventDefault()
        end.focus()
      } else if (!event.shiftKey && (document.activeElement === end || !dialog.contains(document.activeElement))) {
        event.preventDefault()
        start.focus()
      }
    }
    dialog.addEventListener('keydown', trapFocus)
    return () => {
      dialog.removeEventListener('keydown', trapFocus)
      dialog.close()
      if (previousFocus?.isConnected) previousFocus.focus()
    }
  }, [])
  return <dialog ref={ref} className="supplier-dialog" aria-labelledby="supplier-dialog-title"
    onCancel={event => { event.preventDefault(); close() }}>
    <h2 id="supplier-dialog-title">{title}</h2>
    {children}
  </dialog>
}

export const formatDate = (value: string) =>
  new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value))
