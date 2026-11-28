import { useState, type FormEvent } from 'react'
import { Link, Navigate, Route, Routes, useNavigate, useParams } from 'react-router'
import { ClipboardCheck, ListChecks, ShieldCheck } from 'lucide-react'
import { AuthGate } from '../suppliers/SupplierArea'
import { api } from '../suppliers/api'
import { signOut } from '../suppliers/auth'
import { Dialog, Loading, Problem } from '../suppliers/ui'
import { useResource } from '../suppliers/useResource'
import { SupplierIntelligence } from './SupplierIntelligence'
import { approvalRoot, approvalUrl, factors, illustrativeWeights, json, orgPath, time,
  type Approval, type FactorCode, type Policy, type Supplier, type Workspace } from './approvalApi'
import './approvals.css'

export function ApprovalArea() {
  return <AuthGate><Workspaces /></AuthGate>
}

function Workspaces() {
  const result = useResource<Workspace[]>(approvalRoot + '/workspaces')
  if (result.error) return <Problem error={result.error} retry={result.reload} />
  if (!result.data) return <Loading>Loading approval workspaces…</Loading>
  if (!result.data.length) return <section className="card supplier-message"><h1>Supplier approvals</h1><p>No workspace membership is available.</p>
    <button className="button secondary" onClick={() => void signOut()}>Sign out</button></section>
  const workspaces = result.data
  return <Routes><Route index element={<Navigate to={workspaces[0]!.id} replace />} />
    <Route path=":org/*" element={<WorkspaceRoutes workspaces={workspaces} />} /></Routes>
}

function WorkspaceRoutes({ workspaces }: { workspaces: Workspace[] }) {
  const { org } = useParams()
  const navigate = useNavigate()
  const workspace = workspaces.find(item => item.id === org)
  if (!workspace) return <section className="card supplier-message"><h1>Workspace unavailable</h1>
    <Link to="/approvals">Choose your workspace</Link></section>
  return <>
    <div className="workspace-tools">
      <label>Workspace<select aria-label="Workspace" value={workspace.id} onChange={event => void navigate(approvalUrl(event.target.value))}>
        {workspaces.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
      </select></label>
      <button className="button secondary" onClick={() => void signOut()}>Sign out</button>
    </div>
    <Routes>
      <Route index element={<CommandCenter key={workspace.id} workspace={workspace} />} />
      <Route path="policies" element={workspace.role === 'ADMIN' ? <Policies key={workspace.id} workspace={workspace} />
        : <p role="alert">Only administrators can publish approval policies.</p>} />
      <Route path=":supplier" element={<SupplierIntelligence workspace={workspace} />} />
    </Routes>
  </>
}

function CommandCenter({ workspace }: { workspace: Workspace }) {
  const [page, setPage] = useState(0)
  const suppliers = useResource<Supplier[]>(orgPath(workspace.id) + '/suppliers')
  const queue = useResource<Approval[]>(workspace.role === 'SUPPLIER' ? null : orgPath(workspace.id) + '/queue?size=10&page=' + page)
  return <section className="supplier-page approval-page">
    <header className="supplier-page-heading approval-heading"><div>
      <p className="approval-kicker"><ShieldCheck size={17} aria-hidden="true" /> Supplier compliance intelligence</p>
      <h1>Approval Command Center</h1><p>Review current requests and procurement evidence for {workspace.name}.</p>
    </div>{workspace.role === 'ADMIN' && <Link className="button" to="policies">Manage approval policy</Link>}</header>
    {workspace.role !== 'SUPPLIER' && <section className="card approval-panel">
      <header><div><h2>{workspace.role === 'REVIEWER' ? 'Assigned approval queue' : 'Pending approvals'}</h2>
        <p>Current policy requests, oldest first.</p></div><ListChecks size={22} aria-hidden="true" /></header>
      {queue.error ? <Problem error={queue.error} retry={queue.reload} /> : !queue.data ? <Loading>Loading approvals…</Loading>
        : queue.data.length ? <ul className="approval-list">{queue.data.map(item => <li key={item.id}>
          <Link to={approvalUrl(workspace.id, item.supplierId)}>
            <div><strong>{item.supplierName}</strong><span>Submitted {time(item.submittedAt)} · Policy v{item.policyVersion}</span></div>
            <span className="approval-badge pending">Step {item.steps.find(step => !step.decision)?.number} of {item.steps.length}</span>
          </Link>
        </li>)}</ul> : <div className="approval-empty"><h3>No pending approvals</h3><p>Current requests will appear here.</p></div>}
      {(page > 0 || queue.data?.length === 10) && <div className="button-row">
        <button className="button secondary" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</button>
        <button className="button secondary" disabled={queue.data?.length !== 10} onClick={() => setPage(page + 1)}>Next</button>
      </div>}
    </section>}
    <section className="card approval-panel">
      <header><div><h2>Supplier workspaces</h2><p>Open a supplier to see its approval journey.</p></div><ClipboardCheck size={22} aria-hidden="true" /></header>
      {suppliers.error ? <Problem error={suppliers.error} retry={suppliers.reload} /> : !suppliers.data ? <Loading>Loading suppliers…</Loading>
        : suppliers.data.length ? <ul className="approval-list">{suppliers.data.map(supplier => <li key={supplier.id}>
          <Link to={approvalUrl(workspace.id, supplier.id)}><strong>{supplier.name}</strong><span>View supplier →</span></Link>
        </li>)}</ul> : <p>No suppliers are available in this workspace.</p>}
    </section>
  </section>
}

function Policies({ workspace }: { workspace: Workspace }) {
  const path = orgPath(workspace.id) + '/policies'
  const result = useResource<Policy[]>(path)
  const [editing, setEditing] = useState(false)
  const current = result.data?.[0]
  return <section className="supplier-page approval-page">
    <Link className="back-link" to={approvalUrl(workspace.id)}>← Approval Command Center</Link>
    <header className="supplier-page-heading approval-heading"><div><h1>Approval policy</h1><p>Configure reviewer stages and advisory risk weights.</p></div>
      <button className="button" disabled={!result.data} onClick={() => setEditing(true)}>Publish policy</button></header>
    <section className="card approval-panel"><h2>Policy versions</h2>
      {result.error ? <Problem error={result.error} retry={result.reload} /> : !result.data ? <Loading>Loading policy…</Loading>
        : result.data.length ? <ul className="approval-list">{result.data.map((policy, index) => <li className="policy-version" key={policy.version}>
          <div><strong>{policy.name} · v{policy.version}</strong><span>{policy.steps} {policy.steps === 1 ? 'step' : 'sequential steps'} · {time(policy.publishedAt)}</span></div>
          <span className={'approval-badge ' + (index === 0 ? 'approved' : '')}>{index === 0 ? 'Current' : 'Historical'}</span>
        </li>)}</ul> : <p>No approval policy has been published.</p>}
    </section>
    {editing && <PolicyEditor current={current} path={path} close={() => setEditing(false)}
      saved={() => { setEditing(false); result.reload() }} />}
  </section>
}

function PolicyEditor({ current, path, close, saved }: { current?: Policy; path: string; close: () => void; saved: () => void }) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>()
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setBusy(true)
    setError(undefined)
    const form = new FormData(event.currentTarget)
    const weights = Object.fromEntries(Object.keys(factors).map(code => [code, Number(form.get(code))]))
    try {
      await api(path, json('POST', { name: form.get('name'), steps: Number(form.get('steps')), separationOfDuties: form.has('separation'),
        weights, expectedVersion: current?.version ?? 0 }))
      saved()
    } catch (failure) { setError(failure) } finally { setBusy(false) }
  }
  return <Dialog title="Publish approval policy" close={() => { if (!busy) close() }}>
    {current && <p className="approval-notice">Publishing requires new approvals under this version. Existing decisions remain in history.</p>}
    <form className="supplier-form approval-form" onSubmit={event => void submit(event)}>
      <label>Policy name<input name="name" required maxLength={120} defaultValue={current?.name} /></label>
      <label>Approval stages<select aria-label="Approval stages" name="steps" defaultValue={current?.steps ?? 1}>
        <option value="1">One stage</option><option value="2">Two sequential stages</option>
      </select></label>
      <label className="approval-checkbox"><input name="separation" type="checkbox" defaultChecked={current?.separationOfDuties ?? true} /> Enforce separation of duties</label>
      <fieldset className="approval-weight-grid"><legend>Advisory risk weights</legend><p>Defaults are illustrative and need domain validation.</p>
        {(Object.keys(factors) as FactorCode[]).map(code => <label key={code}>{factors[code]}
          <input type="number" max={100} min={0} required name={code} defaultValue={(current?.weights ?? illustrativeWeights)[code]} /></label>)}
      </fieldset>
      {error !== undefined && <Problem error={error} />}
      <div className="button-row"><button className="button" disabled={busy}>{busy ? 'Publishing…' : 'Confirm publication'}</button>
        <button className="button secondary" type="button" disabled={busy} onClick={close}>Cancel</button></div>
    </form>
  </Dialog>
}
