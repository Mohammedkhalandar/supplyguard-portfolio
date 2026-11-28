import { useState, type FormEvent } from 'react'
import { Link, Navigate, Route, Routes, useNavigate, useParams, useSearchParams } from 'react-router'
import { FileCheck2, FileUp, Filter, ShieldCheck } from 'lucide-react'
import { motion, useReducedMotion } from 'motion/react'
import { AuthGate } from '../suppliers/SupplierArea'
import { signOut } from '../suppliers/auth'
import { api } from '../suppliers/api'
import { Dialog, Loading, Problem } from '../suppliers/ui'
import { useResource } from '../suppliers/useResource'
import { DocumentUpload } from './DocumentUpload'
import { DocumentReview } from './DocumentReview'
import { date, json, root, words, workspaceApi, type CoverageRow, type Detail, type Member,
  type Page, type Requirement, type Reviewer, type Supplier } from './documentsApi'
import './documents.css'

const DOCUMENT_STATES = ['DRAFT', 'UPLOADED', 'VALIDATING', 'PENDING_REVIEW', 'APPROVED', 'REJECTED',
  'CHANGES_REQUESTED', 'REVOKED', 'UPLOAD_EXPIRED'] as const

export function DocumentArea() {
  return <AuthGate><Workspaces /></AuthGate>
}

function Workspaces() {
  const result = useResource<Member[]>(root + '/workspaces')
  if (result.error) return <Problem error={result.error} retry={result.reload} />
  if (!result.data) return <Loading>Loading document workspaces…</Loading>
  if (!result.data.length) return <div className="card supplier-message"><h1>Compliance documents</h1>
    <p>Your account has no workspace membership.</p><button className="button secondary" onClick={() => void signOut()}>Sign out</button></div>
  const workspaces = result.data
  return <Routes><Route index element={<Navigate replace to={workspaces[0]!.id} />} />
    <Route path=":org/*" element={<Workspace workspaces={workspaces} />} /></Routes>
}

function Workspace({ workspaces }: { workspaces: Member[] }) {
  const { org } = useParams()
  const navigate = useNavigate()
  const member = workspaces.find(workspace => workspace.id === org)
  if (!member) return <section className="card supplier-message"><h1>Workspace unavailable</h1><Link to="/documents">Choose your workspace</Link></section>
  return <>
    <div className="workspace-tools">
      <label>Workspace<select aria-label="Workspace" value={member.id} onChange={event => void navigate('/documents/' + event.target.value)}>
        {workspaces.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
      </select></label>
      <button className="button secondary" onClick={() => void signOut()}>Sign out</button>
    </div>
    <Routes>
      <Route index element={<Inventory key={member.id} member={member} />} />
      <Route path="requirements" element={member.role === 'ADMIN' ? <Requirements key={member.id} member={member} />
        : <p role="alert">Only workspace administrators manage requirements.</p>} />
      <Route path=":document" element={<DocumentReview member={member} />} />
    </Routes>
  </>
}

export function DocStatus({ value }: { value: string }) {
  return <span className={'doc-status ' + value.toLowerCase()}>{words(value)}</span>
}

function Inventory({ member }: { member: Member }) {
  const [params, setParams] = useSearchParams()
  const suppliers = useResource<Supplier[]>(workspaceApi(member.id) + '/suppliers')
  const supplier = params.get('supplier') || (member.role === 'SUPPLIER' ? suppliers.data?.[0]?.id : '') || ''
  const [query, setQuery] = useState(params.get('search') ?? '')
  const [upload, setUpload] = useState<CoverageRow>()
  const page = Math.max(0, Number.parseInt(params.get('page') ?? '0', 10) || 0)
  const requestedState = params.get('state') ?? ''
  // OAuth callbacks may briefly leave an opaque `state` query value in the URL.
  // Only forward a document-state enum to the inventory endpoint.
  const state = (DOCUMENT_STATES as readonly string[]).includes(requestedState) ? requestedState : ''
  const expiration = params.get('expiration') ?? ''
  const coverage = useResource<CoverageRow[]>(supplier ? workspaceApi(member.id) + '/suppliers/' + supplier + '/coverage' : null)
  const listParams = new URLSearchParams({ page: String(page), size: '10', search: params.get('search') ?? '' })
  if (supplier) listParams.set('supplier', supplier)
  if (state) listParams.set('state', state)
  if (expiration === 'expired') listParams.set('expired', 'true')
  if (expiration === 'soon') listParams.set('expiresIn', '30')
  const inventory = useResource<Page>(workspaceApi(member.id) + '/inventory?' + listParams)
  const navigate = useNavigate()
  const reduced = useReducedMotion()
  const base = '/documents/' + member.id
  function filter(key: string, value: string) {
    const next = new URLSearchParams(params)
    if (value) next.set(key, value)
    else next.delete(key)
    if (key !== 'page') next.delete('page')
    setParams(next)
  }
  function uploaded(detail: Detail) {
    setUpload(undefined)
    void navigate(base + '/' + detail.document.id)
  }

  const mandatory = coverage.data?.filter(item => item.mandatory) ?? []
  const valid = mandatory.filter(item => item.coverage === 'VALID').length
  return <motion.section className="supplier-page document-page" initial={reduced ? false : { opacity: .7, y: 4 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: .18 }}>
    <header className="supplier-page-heading doc-heading">
      <div><p className="doc-kicker"><ShieldCheck size={17} aria-hidden="true" /> Compliance workspace</p>
        <h1>Document center</h1><p>Track evidence, review decisions and upcoming expirations for {member.name}.</p></div>
      {member.role === 'ADMIN' && <Link className="button secondary" to={base + '/requirements'}>Manage requirements</Link>}
      {member.role === 'REVIEWER' && <button className="button" onClick={() => filter('state', 'PENDING_REVIEW')}><Filter size={16} aria-hidden="true" /> Review queue</button>}
    </header>
    {suppliers.error ? <Problem error={suppliers.error} retry={suppliers.reload} /> : suppliers.data && <label className="doc-supplier-select">Supplier
      <select aria-label="Supplier" value={supplier} onChange={event => filter('supplier', event.target.value)}>
        {member.role !== 'SUPPLIER' && <option value="">All suppliers</option>}
        {member.role === 'SUPPLIER' && !suppliers.data.length && <option value="">No linked suppliers</option>}
        {suppliers.data.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
      </select>
    </label>}
    {supplier && <section className="card doc-coverage" aria-labelledby="coverage-title">
      <header><div><h2 id="coverage-title">Required-document coverage</h2><p>Based on the latest evidence for this supplier.</p></div>
        {coverage.data && <strong>{valid} / {mandatory.length} mandatory valid</strong>}</header>
      {coverage.error ? <Problem error={coverage.error} retry={coverage.reload} /> : !coverage.data ? <p role="status">Loading coverage…</p>
        : !coverage.data.length ? <p>No active requirements apply to this supplier.</p>
        : <ul>{coverage.data.map(item => <li key={item.requirementId}><div><strong>{item.requirementName}</strong>
          <span>{item.mandatory ? 'Mandatory' : 'Optional'}</span></div><DocStatus value={item.coverage} />
          {item.documentId ? <Link className="button secondary" to={base + '/' + item.documentId}>View evidence</Link>
            : member.role === 'SUPPLIER' && <button className="button secondary" onClick={() => setUpload(item)}><FileUp size={16} aria-hidden="true" /> Upload</button>}</li>)}</ul>}
    </section>}
    <section className="card directory">
      <form className="directory-controls" onSubmit={event => { event.preventDefault(); filter('search', query.trim()) }}>
        <label className="directory-search">Search documents<span><input type="search" aria-label="Search documents" maxLength={160}
          placeholder="Requirement, supplier or filename" value={query} onChange={event => setQuery(event.target.value)} />
          <button className="button secondary">Search</button></span></label>
        <label>Review state<select aria-label="Review state" value={state} onChange={event => filter('state', event.target.value)}>
          <option value="">Any state</option>{DOCUMENT_STATES
            .map(value => <option key={value} value={value}>{words(value)}</option>)}
        </select></label>
        <label>Expiration<select aria-label="Expiration" value={expiration} onChange={event => filter('expiration', event.target.value)}>
          <option value="">Any expiration</option><option value="soon">Next 30 days</option><option value="expired">Expired</option>
        </select></label>
      </form>
      {inventory.error ? <div className="directory-empty"><Problem error={inventory.error} retry={inventory.reload} /></div>
        : !inventory.data ? <Loading>Loading document inventory…</Loading>
        : !inventory.data.items.length ? <div className="directory-empty"><span className="tile"><FileCheck2 size={20} aria-hidden="true" /></span>
          <h2>No matching documents</h2><p>{member.role === 'SUPPLIER' ? 'Choose an applicable requirement above to submit evidence.' : 'Evidence appears when suppliers start document submissions.'}</p></div>
        : <>
          <ul className="doc-inventory">{inventory.data.items.map(item => <li key={item.id}>
            <Link to={base + '/' + item.id}>
              <span className="tile"><FileCheck2 size={19} aria-hidden="true" /></span>
              <span className="doc-row-name"><strong>{item.requirementName}</strong><small>{item.supplierName} · Version {item.current.number}</small></span>
              <DocStatus value={item.coverage === 'EXPIRED' ? 'EXPIRED' : item.current.state} />
              <small>{item.current.expiresAt ? 'Expires ' + date(item.current.expiresAt) : 'No expiry recorded'}</small>
            </Link>
          </li>)}</ul>
          <div className="directory-pagination"><p role="status">{inventory.data.total} documents</p><div className="button-row">
            <button className="button secondary" disabled={page === 0} onClick={() => filter('page', String(page - 1))}>Previous</button>
            <button className="button secondary" disabled={(page + 1) * 10 >= inventory.data.total} onClick={() => filter('page', String(page + 1))}>Next</button>
          </div></div>
        </>}
    </section>
    {upload && <DocumentUpload org={member.id} supplier={supplier} requirement={upload.requirementId} close={() => setUpload(undefined)} completed={uploaded} />}
  </motion.section>
}

function Requirements({ member }: { member: Member }) {
  const path = workspaceApi(member.id)
  const requirements = useResource<Requirement[]>(path + '/requirements')
  const reviewers = useResource<Reviewer[]>(path + '/reviewers')
  const [editing, setEditing] = useState<Requirement | 'new'>()
  return <section className="supplier-page document-page">
    <Link className="back-link" to={'/documents/' + member.id}>← Document center</Link>
    <header className="supplier-page-heading"><div><h1>Compliance requirements</h1><p>Set required evidence, expiry rules and reviewer assignments.</p></div>
      <button className="button" disabled={!reviewers.data?.length} onClick={() => setEditing('new')}>Add requirement</button></header>
    {reviewers.error ? <Problem error={reviewers.error} retry={reviewers.reload} />
      : reviewers.data?.length === 0 && <p className="card supplier-message">Assign a workspace member the reviewer role before adding a requirement.</p>}
    {requirements.error ? <Problem error={requirements.error} retry={requirements.reload} /> : !requirements.data ? <Loading>Loading requirements…</Loading>
      : <section className="card doc-coverage"><h2>Document definitions</h2>
        {requirements.data.length === 0 ? <p>No requirements configured.</p> : <ul>{requirements.data.map(item => <li key={item.id}>
          <div><strong>{item.name}</strong><span>{item.code} · {item.country ?? 'All countries'} · {item.mandatory ? 'Mandatory' : 'Optional'}</span></div>
          <DocStatus value={item.enabled ? 'ACTIVE' : 'INACTIVE'} />
          <button className="button secondary" onClick={() => setEditing(item)}>Edit</button>
        </li>)}</ul>}</section>}
    {editing && reviewers.data && <RequirementEditor current={editing === 'new' ? undefined : editing} reviewers={reviewers.data}
      path={path} close={() => setEditing(undefined)} saved={() => { setEditing(undefined); requirements.reload() }} />}
  </section>
}

function RequirementEditor({ current, reviewers, path, close, saved }: {
  current?: Requirement; reviewers: Reviewer[]; path: string; close: () => void; saved: () => void
}) {
  const [error, setError] = useState<unknown>()
  const [busy, setBusy] = useState(false)
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setBusy(true)
    setError(undefined)
    const fields = new FormData(event.currentTarget)
    const input = {
      code: String(fields.get('code')).trim(), name: String(fields.get('name')).trim(),
      description: String(fields.get('description')).trim(), country: String(fields.get('country')).trim().toUpperCase() || null,
      mandatory: fields.has('mandatory'), enabled: fields.has('enabled'),
      validityDays: fields.get('validityDays') ? Number(fields.get('validityDays')) : null,
      reviewerId: fields.get('reviewerId'), version: current?.version ?? null,
    }
    try {
      await api(path + '/requirements' + (current ? '/' + current.id : ''), json(current ? 'PUT' : 'POST', input))
      saved()
    } catch (failure) { setError(failure) } finally { setBusy(false) }
  }
  return <Dialog title={current ? 'Edit requirement' : 'Add requirement'} close={() => { if (!busy) close() }}>
    <form className="supplier-form doc-form" onSubmit={event => void submit(event)}>
      <label>Definition code<input name="code" readOnly={!!current} pattern="[A-Z][A-Z0-9_]{1,39}" required maxLength={40} defaultValue={current?.code} placeholder="BUSINESS_REGISTRATION" /></label>
      <label>Requirement name<input name="name" required maxLength={120} defaultValue={current?.name} /></label>
      <label>Description<textarea name="description" maxLength={1000} defaultValue={current?.description} /></label>
      <label>Country applicability<input name="country" maxLength={2} pattern="[A-Za-z]{2}" defaultValue={current?.country ?? ''} placeholder="All countries" /></label>
      <label>Validity days<input type="number" name="validityDays" min={1} max={3650} defaultValue={current?.validityDays ?? ''} placeholder="Use the document expiry date" /></label>
      <label>Assigned reviewer<select name="reviewerId" required defaultValue={current?.reviewerId ?? ''}>
        <option value="" disabled>Choose a reviewer</option>{reviewers.map(reviewer => <option key={reviewer.id} value={reviewer.id}>{reviewer.identity}</option>)}</select></label>
      <label className="doc-checkbox"><input type="checkbox" name="mandatory" defaultChecked={current?.mandatory ?? true} /> Mandatory</label>
      <label className="doc-checkbox"><input type="checkbox" name="enabled" defaultChecked={current?.enabled ?? true} /> Enabled</label>
      {error !== undefined && <Problem error={error} />}
      <div className="button-row"><button className="button" disabled={busy}>{busy ? 'Saving…' : 'Save requirement'}</button>
        <button type="button" className="button secondary" disabled={busy} onClick={close}>Cancel</button></div>
    </form>
  </Dialog>
}
