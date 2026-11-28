import { lazy, Suspense, useEffect, useRef, useState } from 'react'
import { NavLink, Route, Routes, useLocation } from 'react-router'

import {
  Activity, Building2, ChevronRight, ClipboardCheck, Files,
  LayoutDashboard, Moon, RefreshCw, ShieldCheck, Sun,
} from 'lucide-react'
import { readHealth, type Health } from './health'

const DocumentArea = lazy(() => import('./documents/DocumentArea').then(module => ({ default: module.DocumentArea })))
const OperationsArea = lazy(() => import('./operations/OperationsArea').then(module => ({ default: module.OperationsArea })))
const ApprovalArea = lazy(() => import('./approvals/ApprovalArea').then(module => ({ default: module.ApprovalArea })))
const SupplierArea = lazy(() => import('./suppliers/SupplierArea').then(module => ({ default: module.SupplierArea })))
const InvitePage = lazy(() => import('./suppliers/SupplierArea').then(module => ({ default: module.InvitePage })))

const healthLabels: Record<Health, string> = {
  checking: 'Checking service',
  operational: 'Operational',
  degraded: 'Service degraded',
  unreachable: 'Service unavailable',
}

export function App() {
  const { pathname } = useLocation()
  const main = useRef<HTMLElement>(null)
  const previousPath = useRef(pathname)
  useEffect(() => {
    if (previousPath.current !== pathname) {
      previousPath.current = pathname
      main.current?.focus()
      window.scrollTo(0, 0)
    }
  }, [pathname])
  const title = pathname.startsWith('/operations') ? 'Operations' : pathname.startsWith('/approvals') ? 'Approvals' : pathname.startsWith('/documents') ? 'Documents' : pathname.startsWith('/suppliers') ? 'Suppliers' : pathname === '/invite' ? 'Invitation' : 'Command Center'
  useEffect(() => { document.title = title + ' | Supplyguard' }, [title])
  const [theme, setTheme] = useState(() => {
    try {
      const saved = localStorage.getItem('supplyguard-theme')
      if (saved === 'dark' || saved === 'light') return saved
    } catch { /* Storage may be blocked in private browsing. */ }
    return matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
  })
  const [health, setHealth] = useState<Health>('checking')
  const [check, setCheck] = useState(0)

  useEffect(() => {
    document.documentElement.dataset.theme = theme
    try {
      localStorage.setItem('supplyguard-theme', theme)
    } catch { /* The theme still applies to this session. */ }
  }, [theme])

  useEffect(() => {
    const controller = new AbortController()
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(5000)])
    void readHealth(signal).then((result) => {
      if (!controller.signal.aborted) setHealth(result)
    })
    return () => controller.abort()
  }, [check])

  return (
    <div className="shell">
      <a href="#main" className="skip">Skip to content</a>
      <aside className="sidebar">
        <NavLink className="brand" to="/"><span className="brand-icon"><ShieldCheck size={21} aria-hidden="true" /></span>Supplyguard</NavLink>
        <nav aria-label="Workspace">
          <span className="nav-label">Workspace</span>
          <NavLink className="nav-link" to="/operations"><LayoutDashboard size={17} aria-hidden="true" /> Command Center</NavLink>
          <NavLink className="nav-link" to="/suppliers"><Building2 size={17} aria-hidden="true" /> Suppliers</NavLink>
          <NavLink className="nav-link" to="/documents"><Files size={17} aria-hidden="true" /> Documents</NavLink>
          <NavLink className="nav-link" to="/approvals"><ClipboardCheck size={17} aria-hidden="true" /> Approvals</NavLink>
        </nav>
        <div className="sidebar-foot">Supplier compliance workspace</div>
      </aside>

      <div className="workspace">
        <header className="topbar">
          <div className="breadcrumb">Workspace <ChevronRight size={14} aria-hidden="true" /> <strong>{title}</strong></div>
          <button className="icon-button" type="button" onClick={() => setTheme(theme === 'dark' ? 'light' : 'dark')}
            aria-label={theme === 'dark' ? 'Switch to light theme' : 'Switch to dark theme'}>
            {theme === 'dark' ? <Sun size={18} aria-hidden="true" /> : <Moon size={18} aria-hidden="true" />}
          </button>
        </header>

        <main id="main" ref={main} tabIndex={-1}>
          <Suspense fallback={<p className="card supplier-message" role="status">Loading workspace…</p>}>
          <Routes>
            <Route path="/operations/*" element={<OperationsArea />} />
            <Route path="/approvals/*" element={<ApprovalArea />} />
            <Route path="/documents/*" element={<DocumentArea />} />
            <Route path="/suppliers/*" element={<SupplierArea />} />
            <Route path="/invite" element={<InvitePage />} />
            <Route path="/" element={<>
          <section className="hero" id="overview" aria-labelledby="dashboard-title">
            <div className="hero-copy">
              <p className="eyebrow"><span /> OPERATIONS OVERVIEW</p>
              <h1 id="dashboard-title">Compliance Command Center</h1>
              <p>Sign in to see live supplier readiness, approval work, and expiring certificates.</p>
              <NavLink className="button" to="/operations">Open workspace operations</NavLink>
            </div>
            <div className="hero-art" aria-hidden="true"><ShieldCheck size={112} strokeWidth={0.75} /></div>
          </section>

            <section className="card panel" aria-labelledby="status-title">
              <header className="panel-header"><div><h2 id="status-title">System status</h2><p>Backend and database availability</p></div><button type="button" className="icon-button" aria-label="Refresh service status" disabled={health === 'checking'}
                onClick={() => { setHealth('checking'); setCheck((attempt) => attempt + 1) }}><RefreshCw size={16} aria-hidden="true" /></button></header>
              <div className="status-row"><span className="tile"><Activity size={19} aria-hidden="true" /></span><span>Application health</span><span role="status" className={`status ${health}`}>{healthLabels[health]}</span></div>
              <p className="status-note">This check reads the backend health endpoint.</p>
            </section>
            </>} />
            <Route path="*" element={<section className="card supplier-message"><h1>Page not found</h1><NavLink to="/">Return to Command Center</NavLink></section>} />
          </Routes>
          </Suspense>
        </main>
      </div>
    </div>
  )
}
