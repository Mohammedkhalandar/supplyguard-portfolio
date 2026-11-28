import { useEffect, useState, type FormEvent } from 'react'
import { Link, useLocation, useNavigate, useParams } from 'react-router'
import { ArrowLeft, Building2, MailPlus, Pencil } from 'lucide-react'
import { api, suppliersApi, type CreatedInvitation, type Draft, type Invitation, type Status, type Supplier, type Workspace } from './api'
import { Dialog, Loading, Problem, StatusPill, SupplierFields, formatDate } from './ui'
import { useResource } from './useResource'

function ProfileEditor({ supplier, path, close, saved }: { supplier: Supplier; path: string; close: () => void; saved: () => void }) {
  const [draft, setDraft] = useState<Draft>({ name: supplier.name, country: supplier.country, contactEmail: supplier.contactEmail })
  const [status, setStatus] = useState<Status>(supplier.status)
  const [pending, setPending] = useState(false)
  const [error, setError] = useState<unknown>()
  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setPending(true)
    setError(undefined)
    try {
      await api<Supplier>(path, { method: 'PUT', body: JSON.stringify({ ...draft, status, version: supplier.version }) })
      saved()
    } catch (failure) { setError(failure) } finally { setPending(false) }
  }
  return <Dialog title="Edit supplier" close={() => { if (!pending) close() }}>
    <form className="supplier-form" onSubmit={event => void save(event)}>
      <SupplierFields draft={draft} change={setDraft} fields={['name', 'country', 'contactEmail']} />
      <label>Status<select aria-label="Status" value={status} onChange={event => setStatus(event.target.value === 'ACTIVE' ? 'ACTIVE' : 'INACTIVE')}>
        <option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option>
      </select></label>
      {error !== undefined && <Problem error={error} />}
      <div className="button-row"><button className="button" disabled={pending}>{pending ? 'Saving…' : 'Save changes'}</button>
        <button type="button" className="button secondary" disabled={pending} onClick={close}>Cancel</button></div>
    </form>
  </Dialog>
}

function Invitations({ supplier, path, canManage }: { supplier: Supplier; path: string; canManage: boolean }) {
  const { data, error, reload } = useResource<Invitation[]>(path)
  const [preview, setPreview] = useState<CreatedInvitation['localEmailPreview']>()
  const [pending, setPending] = useState(false)
  const [failure, setFailure] = useState<unknown>()
  const [copy, setCopy] = useState('')
  async function invite() {
    setPending(true)
    setFailure(undefined)
    setCopy('')
    try {
      const created = await api<CreatedInvitation>(path, { method: 'POST' })
      setPreview(created.localEmailPreview)
      reload()
    } catch (error) { setFailure(error) } finally { setPending(false) }
  }
  async function copyLink(url: string) {
    try {
      await navigator.clipboard.writeText(url)
      setCopy('Invitation link copied.')
    } catch { setCopy('Select the link field to copy it manually.') }
  }
  return <section className="card profile-panel">
    <header><div><h2>Invitations</h2><p>Give the supplier contact a one-time link to join.</p></div>
      {canManage && <button className="button secondary" disabled={pending || supplier.status !== 'ACTIVE'} onClick={() => void invite()}>
        <MailPlus size={17} aria-hidden="true" /> {pending ? 'Creating…' : 'Create invitation'}
      </button>}</header>
    {supplier.status === 'INACTIVE' && <p>Activate this supplier to create an invitation.</p>}
    {failure !== undefined && <Problem error={failure} />}
    {error !== undefined ? <Problem error={error} retry={reload} /> : !data ? <p role="status">Loading invitations…</p>
      : data.length === 0 ? <p className="muted">No invitations yet.</p>
      : <ul className="invitation-list">{data.map(item => <li key={item.id}>
        <div><strong>{item.email}</strong><span>{item.acceptedAt ? 'Accepted ' + formatDate(item.acceptedAt) : 'Expires ' + formatDate(item.expiresAt)}</span></div>
        <span className="supplier-status">{item.acceptedAt ? 'Accepted' : Date.parse(item.expiresAt) <= Date.now() ? 'Expired' : 'Pending'}</span>
      </li>)}</ul>}
    {preview && <Dialog title="Local email preview" close={() => setPreview(undefined)}>
      <p>The invitation was created. No email was sent. Copy the link to test acceptance in a separate browser session.</p>
      <dl className="supplier-facts"><div><dt>To</dt><dd>{preview.to}</dd></div><div><dt>Subject</dt><dd>{preview.subject}</dd></div></dl>
      <label>Invitation link<input readOnly value={preview.acceptanceUrl} onFocus={event => event.target.select()} /></label>
      {copy && <p role="status">{copy}</p>}
      <div className="button-row"><button className="button" onClick={() => void copyLink(preview.acceptanceUrl)}>Copy link</button>
        <button className="button secondary" onClick={() => setPreview(undefined)}>Done</button></div>
    </Dialog>}
  </section>
}

export function SupplierProfile({ workspace }: { workspace: Workspace }) {
  const { supplier: id } = useParams()
  const path = suppliersApi(workspace.id) + '/' + encodeURIComponent(id ?? '')
  return <ProfileContent key={path} workspace={workspace} path={path} />
}

function ProfileContent({ workspace, path }: { workspace: Workspace; path: string }) {
  const { data, error, reload } = useResource<Supplier>(path)
  const { state, pathname } = useLocation()
  const navigate = useNavigate()
  const [editing, setEditing] = useState(false)
  const [message, setMessage] = useState(state?.created ? 'Supplier registered.' : '')
  useEffect(() => {
    if (state?.created) void navigate(pathname, { replace: true })
  }, [navigate, pathname, state])
  return <section className="supplier-page">
    <Link className="back-link" to={'/suppliers/' + workspace.id}><ArrowLeft size={17} aria-hidden="true" /> Supplier directory</Link>
    {error !== undefined ? <Problem error={error} retry={reload} /> : !data ? <Loading>Loading supplier profile…</Loading>
      : <>
        <header className="supplier-page-heading">
          <div><span className="tile"><Building2 size={20} aria-hidden="true" /></span><h1>{data.name}</h1><p>{workspace.name}</p></div>
          <div className="button-row"><StatusPill status={data.status} />
            <Link className="button secondary" to={'/documents/' + workspace.id + '?supplier=' + data.id}>Compliance documents</Link>
            <Link className="button secondary" to={'/approvals/' + workspace.id + '/' + data.id}>Approvals and eligibility</Link>
            {workspace.canManageSuppliers && <button className="button" onClick={() => setEditing(true)}><Pencil size={16} aria-hidden="true" /> Edit supplier</button>}
          </div>
        </header>
        {message && <p role="status" className="form-success">{message}</p>}
        <section className="card profile-panel"><h2>Supplier profile</h2>
          <dl className="supplier-facts">
            <div><dt>Primary contact</dt><dd>{data.contactEmail}</dd></div><div><dt>Country</dt><dd>{data.country}</dd></div>
            <div><dt>Registered</dt><dd>{formatDate(data.createdAt)}</dd></div><div><dt>Last updated</dt><dd>{formatDate(data.updatedAt)}</dd></div>
          </dl>
        </section>
        <Invitations supplier={data} path={path + '/invitations'} canManage={workspace.canManageSuppliers} />
        {editing && <ProfileEditor supplier={data} path={path} close={() => setEditing(false)}
          saved={() => { setEditing(false); setMessage('Supplier profile saved.'); reload() }} />}
      </>}
  </section>
}
