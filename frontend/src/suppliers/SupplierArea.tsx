import { useEffect, useState, type ReactNode } from 'react'
import { Link, Navigate, Route, Routes, useNavigate, useParams } from 'react-router'
import { ApiError, api, type Workspace } from './api'
import { initializeAuth, signOut } from './auth'
import { SupplierDirectory } from './SupplierDirectory'
import { SupplierProfile } from './SupplierProfile'
import { SupplierWizard } from './SupplierWizard'
import { useResource } from './useResource'

import { Loading, Problem, login } from './ui'

export function AuthGate({ children }: { children: ReactNode }) {
  const [state, setState] = useState<'loading' | 'signed-in' | 'signed-out' | 'error'>('loading')
  useEffect(() => {
    let mounted = true
    void initializeAuth().then(
      authenticated => { if (mounted) setState(authenticated ? 'signed-in' : 'signed-out') },
      () => { if (mounted) setState('error') },
    )
    return () => { mounted = false }
  }, [])
  if (state === 'loading') return <Loading>Checking your session…</Loading>
  if (state === 'error') return <Problem error={new ApiError('Could not connect to Keycloak. Check that the identity service is running.', 503)} retry={() => location.reload()} />
  if (state === 'signed-out') return <section className="card supplier-message">
    <h1>Sign in to Supplyguard</h1>
    <p>Use your workspace account to continue.</p>
    <button className="button" onClick={login}>Sign in</button>
  </section>
  return children
}

function WorkspaceRoutes({ workspaces }: { workspaces: Workspace[] }) {
  const { org } = useParams()
  const navigate = useNavigate()
  const workspace = workspaces.find(item => item.id === org)
  if (!workspace) return <Problem error={new ApiError('Workspace not found.', 404)} />
  return <>
    <div className="workspace-tools">
      <label>Workspace
        <select aria-label="Workspace" value={workspace.id} onChange={event => void navigate('/suppliers/' + event.target.value)}>
          {workspaces.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
        </select>
      </label>
      <button className="button secondary" onClick={() => void signOut()}>Sign out</button>
    </div>
    <Routes>
      <Route index element={<SupplierDirectory key={workspace.id} workspace={workspace} />} />
      <Route path="new" element={workspace.canManageSuppliers
        ? <SupplierWizard key={workspace.id} workspace={workspace} />
        : <Problem error={new ApiError('Your workspace role cannot create suppliers.', 403)} />} />
      <Route path=":supplier" element={<SupplierProfile workspace={workspace} />} />
    </Routes>
  </>
}

function WorkspaceDirectory() {
  const { data, error, reload } = useResource<Workspace[]>('/workspaces')
  if (error) return <Problem error={error} retry={reload} />
  if (!data) return <Loading>Loading workspaces…</Loading>
  const available = data.filter(workspace => workspace.role !== 'SUPPLIER')
  if (!available.length) return <section className="card supplier-message">
    <h1>No supplier workspace</h1>
    <p>Ask a workspace administrator to grant directory access.</p>
    <button className="button secondary" onClick={() => void signOut()}>Sign out</button>
  </section>
  return <Routes>
    <Route index element={<Navigate replace to={available[0]!.id} />} />
    <Route path=":org/*" element={<WorkspaceRoutes workspaces={available} />} />
  </Routes>
}

export function SupplierArea() {
  return <AuthGate><WorkspaceDirectory /></AuthGate>
}

function InvitationAcceptance({ token }: { token: string }) {
  const [pending, setPending] = useState(false)
  const [accepted, setAccepted] = useState(false)
  const [error, setError] = useState<unknown>()
  async function accept() {
    setPending(true)
    setError(undefined)
    try {
      await api('/invitations/accept', { method: 'POST', body: JSON.stringify({ token }) })
      sessionStorage.removeItem('supplyguard-invitation')
      setAccepted(true)
    } catch (failure) { setError(failure) } finally { setPending(false) }
  }
  return <section className="card supplier-message">
    <h1>Supplier invitation</h1>
    {accepted ? <p role="status">Invitation accepted. Your supplier contact is linked to the workspace.</p>
      : <><p>Accept with the verified email address listed on your invitation.</p>
        {error !== undefined && <Problem error={error} />}
        <button className="button" disabled={pending} onClick={() => void accept()}>{pending ? 'Accepting…' : 'Accept invitation'}</button>
      </>}
    <div className="button-row"><Link className="button secondary" to="/">Command Center</Link><button className="button secondary" onClick={() => void signOut()}>Sign out</button></div>
  </section>
}

export function InvitePage() {
  const [invitation, setInvitation] = useState({ token: '', revision: 0 })
  useEffect(() => {
    function captureInvitation() {
      const incoming = location.hash.slice(1)
      if (incoming === 'main') return
      if (incoming) {
        if (/^[A-Za-z0-9_-]{43}$/.test(incoming)) sessionStorage.setItem('supplyguard-invitation', incoming)
        else sessionStorage.removeItem('supplyguard-invitation')
        history.replaceState(history.state, '', location.pathname + location.search)
      }
      const token = sessionStorage.getItem('supplyguard-invitation') ?? ''
      setInvitation(previous => ({ token, revision: previous.revision + 1 }))
    }
    captureInvitation()
    window.addEventListener('hashchange', captureInvitation)
    return () => window.removeEventListener('hashchange', captureInvitation)
  }, [])
  return invitation.token ? <AuthGate><InvitationAcceptance key={invitation.revision} token={invitation.token} /></AuthGate>
    : <section className="card supplier-message"><h1>Supplier invitation</h1><p>Open the complete invitation link to continue.</p></section>
}
