import { useCallback, useEffect, useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { ShieldCheck, RefreshCw, Activity } from 'lucide-react'
import { motion, useReducedMotion } from 'motion/react'
import { api, ApiError } from '../suppliers/api'
import { Dialog, Loading, Problem } from '../suppliers/ui'
import { useResource } from '../suppliers/useResource'
import { approvalUrl, factors, json, orgPath, supplierPath, time, words, type Approval, type Eligibility,
  type Journey, type Reviewer, type Risk, type Step, type Supplier, type Workspace } from './approvalApi'

type Action = { type: 'assign' | 'decide'; request: Approval; step: Step }
  | { type: 'suspend' | 'start' } | { type: 'reinstate'; suspensionId: string }

function Badge({ status }: { status: string }) {
  return <span className={'approval-badge ' + status.toLowerCase()}>{words(status)}</span>
}

export function SupplierIntelligence({ workspace }: { workspace: Workspace }) {
  const { supplier } = useParams()
  return <Intelligence key={workspace.id + '/' + supplier} workspace={workspace} id={supplier ?? ''} />
}

function Intelligence({ workspace, id }: { workspace: Workspace; id: string }) {
  const base = supplierPath(workspace.id, id)
  const employee = workspace.role !== 'SUPPLIER'
  const manager = workspace.role === 'ADMIN'
  const list = useResource<Supplier[]>(orgPath(workspace.id) + '/suppliers')
  const journey = useResource<Journey>(base + '/history')
  const eligibility = useResource<Eligibility>(employee ? base + '/eligibility' : null)
  const risk = useResource<Risk>(employee ? base + '/risk' : null)
  const reviewers = useResource<Reviewer[]>(manager ? orgPath(workspace.id) + '/reviewers' : null)
  const [action, setAction] = useState<Action>()
  const [message, setMessage] = useState('')
  const reloadEligibility = eligibility.reload
  const reloadRisk = risk.reload
  const refresh = useCallback(() => {
    reloadEligibility()
    reloadRisk()
  }, [reloadEligibility, reloadRisk])
  const evidence = eligibility.data?.evidence
  useEffect(() => {
    if (!employee) return
    const onFocus = () => { if (document.visibilityState === 'visible') refresh() }
    window.addEventListener('focus', onFocus)
    document.addEventListener('visibilitychange', onFocus)
    const future = evidence?.map(item => item.expiresAt ? Date.parse(item.expiresAt) - Date.now() : -1)
      .filter(delay => delay > 0) ?? []
    const delay = Math.min(15000, Math.min(...future) + 50)
    const timer = window.setTimeout(onFocus, delay)
    return () => {
      window.removeEventListener('focus', onFocus)
      document.removeEventListener('visibilitychange', onFocus)
      clearTimeout(timer)
    }
  }, [employee, evidence, refresh])

  const supplier = list.data?.find(item => item.id === id)
  const documentUrl = '/documents/' + workspace.id + '?supplier=' + id
  if (journey.error) return <><Link className="back-link" to={approvalUrl(workspace.id)}>Approval Command Center</Link>
    <Problem error={journey.error} retry={journey.reload} /></>
  if (!journey.data) return <Loading>Loading approval journey…</Loading>
  const details = journey.data
  const current = details.requests.find(item => item.policyVersion === details.currentPolicyVersion)
  const suspension = details.suspensions.find(item => !item.reinstatedAt)
  const canStart = workspace.role !== 'REVIEWER' && details.currentPolicyVersion !== null
    && current?.status !== 'PENDING' && current?.status !== 'APPROVED'
  function updated(text: string) {
    setAction(undefined)
    setMessage(text)
    journey.reload()
    eligibility.reload()
    risk.reload()
  }

  return <section className="supplier-page approval-page">
    <Link className="back-link" to={approvalUrl(workspace.id)}>← Approval Command Center</Link>
    <header className="supplier-page-heading approval-heading"><div><p className="approval-kicker"><ShieldCheck size={17} aria-hidden="true" /> Supplier compliance intelligence</p>
      <h1>{supplier?.name ?? 'Supplier approval journey'}</h1>
      <p>Policy {details.currentPolicyVersion === null ? 'awaiting publication' : 'v' + details.currentPolicyVersion}
        {supplier ? ' · Onboarding ' + words(supplier.onboardingStatus) : ''}</p></div>
      <div className="button-row">
        <Link className="button secondary" to={documentUrl}>Compliance documents</Link>
        {manager && <button className="button secondary" onClick={() => setAction(suspension ? { type: 'reinstate', suspensionId: suspension.id } : { type: 'suspend' })}>
          {suspension ? 'Reinstate supplier' : 'Suspend supplier'}</button>}
        {canStart && <button className="button" onClick={() => setAction({ type: 'start' })}>{current ? 'Resubmit approval' : 'Request approval'}</button>}
      </div>
    </header>
    {message && <p className="form-success" role="status">{message}</p>}
    {suspension && <p className="approval-notice"><strong>Supplier suspended.</strong> {suspension.reason}</p>}
    <div className="approval-dashboard">
      <section className="card approval-panel">
        <header><div><h2>Approval journey</h2><p>Assigned stages and recorded decisions.</p></div>{current && <Badge status={current.status} />}</header>
        {current ? <Steps request={current} manager={manager} reviewers={reviewers.data ?? []} choose={setAction} />
          : <div className="approval-empty"><h3>No request under the current policy</h3><p>Historical decisions are available below.</p></div>}
        {manager && reviewers.error !== undefined && <Problem error={reviewers.error} retry={reviewers.reload} />}
      </section>
      {employee && <section className="card approval-panel">
        <header><div><h2>Procurement eligibility</h2><p>Evaluated from the current policy and evidence.</p></div>
          <button className="icon-button" aria-label="Refresh eligibility" onClick={refresh}><RefreshCw size={18} aria-hidden="true" /></button></header>
        {eligibility.error ? <Problem error={eligibility.error} retry={eligibility.reload} /> : !eligibility.data ? <p role="status">Evaluating eligibility…</p>
          : <EligibilityPanel value={eligibility.data} documentUrl={documentUrl} />}
      </section>}
    </div>
    {employee && <RiskPanel value={risk.data} error={risk.error} path={base + '/risk/assessments'} refresh={risk.reload}
      canRecord={manager || workspace.role === 'PROCUREMENT'} />}
    <section className="card approval-panel"><h2>Approval history</h2>
      {!details.requests.length && <p>No approval requests recorded.</p>}
      {details.requests.map((request, index) => <details key={request.id} open={index === 0 && request.id !== current?.id ? true : undefined}>
        <summary><strong>Policy v{request.policyVersion}</strong> <Badge status={request.status} /> <span>{time(request.submittedAt)}</span></summary>
        <Steps request={request} manager={false} reviewers={reviewers.data ?? []} />
      </details>)}
      {details.audit.length > 0 && <details><summary>Audit events ({details.audit.length})</summary><ol className="approval-events">{details.audit.map(item => <li key={item.id}>
        <strong>{words(item.action)}</strong><span>{time(item.timestamp)} · Actor {item.actorId}</span>{item.detail && <p>{item.detail}</p>}
      </li>)}</ol></details>}
      {details.suspensions.length > 0 && <details><summary>Suspension history ({details.suspensions.length})</summary>
        <ol className="approval-events">{details.suspensions.map(item => <li key={item.id}><strong>{item.reason}</strong>
          <span>Suspended {time(item.suspendedAt)}</span>{item.reinstatedAt && <p>Reinstated {time(item.reinstatedAt)} · {item.reinstatementReason}</p>}</li>)}</ol></details>}
    </section>
    {action && <ActionDialog action={action} base={base} org={workspace.id} reviewers={reviewers.data ?? []}
      close={() => setAction(undefined)} updated={updated} reload={() => { setAction(undefined); journey.reload(); eligibility.reload() }} />}
  </section>
}

function Steps({ request, manager, reviewers, choose }: { request: Approval; manager: boolean; reviewers: Reviewer[]; choose?: (action: Action) => void }) {
  const activeStep = request.steps.find(item => !item.decision)?.number
  const reduced = useReducedMotion()
  return <ol className="approval-steps">{request.steps.map(step => {
    const current = step.number === activeStep && request.status === 'PENDING'
    return <motion.li key={step.number} initial={reduced ? false : { opacity: .78 }} animate={{ opacity: 1 }}
      transition={{ duration: reduced ? 0 : .17 }} aria-current={current ? 'step' : undefined}>
      <span className="approval-step-number" aria-hidden="true">{step.number}</span>
      <div className="approval-stage"><h3>Stage {step.number}</h3>
        <p>{step.reviewerId ? 'Reviewer ' + (reviewers.find(item => item.id === step.reviewerId)?.subject ?? step.reviewerId) : 'Awaiting assignment'}</p>
        {step.reason && <p>{step.reason}</p>}{step.decidedAt && <small>{time(step.decidedAt)}</small>}
        <div className="button-row">
          {manager && choose && request.status === 'PENDING' && !step.decision && <button className="button secondary"
            onClick={() => choose({ type: 'assign', request, step })}>{step.reviewerId ? 'Reassign reviewer' : 'Assign reviewer'}</button>}
          {choose && current && request.canDecide && <button className="button" onClick={() => choose({ type: 'decide', request, step })}>Review decision</button>}
        </div>
      </div>
      <Badge status={step.decision ?? (current ? 'CURRENT' : 'WAITING')} />
    </motion.li>
  })}</ol>
}

function EligibilityPanel({ value, documentUrl }: { value: Eligibility; documentUrl: string }) {
  const reduced = useReducedMotion()
  return <motion.div className="eligibility-body" initial={reduced ? false : { opacity: .75 }} animate={{ opacity: 1 }}
    transition={{ duration: reduced ? 0 : .16 }}>
    <div role="status"><Badge status={value.status} /></div>
    <p className="muted">Checked {time(value.evaluatedAt)}{value.policyVersion && ' · Policy v' + value.policyVersion}</p>
    {value.reasons.length ? <ul className="eligibility-reasons">{value.reasons.map(item =>
      <li key={item.code + item.requirementId}><strong>{item.requirementName ?? words(item.code)}</strong>
        <p>{item.explanation}</p><small>{item.remediation}</small></li>)}</ul>
      : <p>Current approval and all applicable mandatory evidence satisfy procurement requirements.</p>}
    <h3>Mandatory evidence</h3>
    {value.evidence.length ? <ul className="approval-evidence">{value.evidence.map(item => <li key={item.requirementId}>
      <div><strong>{item.name}</strong>{item.expiresAt && <p className="muted">Expires {time(item.expiresAt)}</p>}</div><Badge status={item.state} />
    </li>)}</ul> : <p>No applicable mandatory evidence.</p>}
    <Link className="back-link" to={documentUrl}>Review compliance evidence</Link>
  </motion.div>
}

function RiskPanel({ value, error, path, refresh, canRecord }: { value?: Risk; error?: unknown; path: string; refresh: () => void; canRecord: boolean }) {
  const [failure, setFailure] = useState<unknown>()
  const [busy, setBusy] = useState(false)
  const [requestKey, setRequestKey] = useState<string>()
  const reduced = useReducedMotion()
  async function record() {
    setBusy(true)
    setFailure(undefined)
    const idempotencyKey = requestKey ?? crypto.randomUUID()
    setRequestKey(idempotencyKey)
    try { await api(path, json('POST', { idempotencyKey })); setRequestKey(undefined); refresh() }
    catch (error) { setFailure(error) } finally { setBusy(false) }
  }
  return <section className="card approval-panel">
    <header><div><h2>Supplier risk intelligence</h2><p>Advisory score with illustrative policy weights.</p></div><Activity size={22} aria-hidden="true" /></header>
    {error ? <Problem error={error} retry={refresh} /> : !value ? <p role="status">Evaluating risk…</p>
      : !value.current ? <p>Publish an approval policy to calculate risk.</p>
      : <>
        <div className="approval-risk-summary"><strong>{value.current.score}<small> / 100</small></strong>
          <div><meter min={0} max={100} value={value.current.score} aria-label="Current advisory risk score" />
            <p className="muted">Policy v{value.current.policyVersion} · {time(value.current.assessedAt)}</p></div>
          {canRecord && <button className="button secondary" disabled={busy} onClick={() => void record()}>{busy ? 'Recording…' : 'Record assessment'}</button>}
        </div>
        {failure !== undefined && <Problem error={failure} />}
        <ul className="approval-evidence">{value.current.factors.map(factor => <li key={factor.code}>
          <div><strong>{factors[factor.code]}</strong><p className="muted">{factor.explanation}</p></div>
          <span>{factor.count} × {factor.weight} = {factor.points}</span>
        </li>)}</ul>
        <h3>Recorded assessments</h3>
        {value.history.length === 0 ? <p>No assessment snapshots recorded.</p> : <>
          <ul className="risk-trend" aria-label="Recent recorded risk scores">{value.history.slice(0, 8).reverse().map(item =>
            <li key={item.id ?? item.assessedAt}><div className="risk-bar-track" aria-hidden="true"><motion.span
              initial={reduced ? false : { height: 0 }} animate={{ height: Math.max(2, item.score) + '%' }} transition={{ duration: reduced ? 0 : .2 }} /></div>
              <strong>{item.score}</strong><small>v{item.policyVersion}</small></li>)}</ul>
          {value.history.map(item => <details key={item.id ?? item.assessedAt}><summary>{time(item.assessedAt)} · Policy v{item.policyVersion} · {item.score}/100</summary>
            <ul className="approval-events">{item.factors.map(factor => <li key={factor.code}>{factors[factor.code]} · {factor.count} × {factor.weight} = {factor.points}</li>)}</ul>
          </details>)}
        </>}
      </>}
  </section>
}

function ActionDialog({ action, base, org, reviewers, close, updated, reload }: {
  action: Action; base: string; org: string; reviewers: Reviewer[]; close: () => void; updated: (message: string) => void; reload: () => void
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>()
  const [idempotencyKey] = useState(() => crypto.randomUUID())
  const labels = { start: 'Submit approval request', assign: 'Assign reviewer', decide: 'Confirm review decision', suspend: 'Suspend supplier', reinstate: 'Reinstate supplier' }
  const success = { start: 'Approval request submitted.', assign: 'Reviewer assignment saved.', decide: 'Decision recorded.', suspend: 'Supplier suspended.', reinstate: 'Supplier reinstated.' }
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    setBusy(true)
    setError(undefined)
    try {
      switch (action.type) {
        case 'assign':
        case 'decide': {
          const path = orgPath(org) + '/requests/' + action.request.id + '/steps/' + action.step.number
          await (action.type === 'assign'
            ? api(path + '/assignment', json('PUT', { reviewerId: form.get('reviewer'), revision: action.request.revision }))
            : api(path + '/decision', json('POST', { decision: form.get('decision'), reason: form.get('reason'), revision: action.request.revision })))
          break
        }
        case 'start': await api(base + '/requests', json('POST', { idempotencyKey })); break
        case 'suspend': await api(base + '/suspend', json('POST', { idempotencyKey, reason: form.get('reason') })); break
        case 'reinstate': await api(base + '/reinstate', json('POST', { suspensionId: action.suspensionId, reason: form.get('reason') }))
      }
      updated(success[action.type])
    } catch (failure) { setError(failure) } finally { setBusy(false) }
  }
  return <Dialog title={labels[action.type]} close={() => { if (!busy) close() }}>
    <form className="supplier-form approval-form" onSubmit={event => void submit(event)}>
      {action.type === 'start' && <p>The request will use the current approval policy.</p>}
      {action.type === 'assign' && <label>Reviewer<select aria-label="Reviewer" name="reviewer" required defaultValue="">
        <option value="" disabled>Choose a reviewer</option>{reviewers.map(person => <option key={person.id} value={person.id}>{person.subject}</option>)}
      </select></label>}
      {action.type === 'decide' && <label>Decision<select aria-label="Decision" name="decision" required defaultValue="">
        <option value="" disabled>Choose a decision</option><option value="APPROVED">Approve</option><option value="REJECTED">Reject</option>
        <option value="CHANGES_REQUESTED">Request changes</option></select></label>}
      {(action.type === 'decide' || action.type === 'reinstate' || action.type === 'suspend') &&
        <label>Reason<textarea name="reason" required maxLength={2000} rows={4} /></label>}
      {error !== undefined && <Problem error={error} />}
      <div className="button-row">
        <button className="button" disabled={busy}>{busy ? 'Saving…' : 'Confirm'}</button>
        <button type="button" className="button secondary" disabled={busy} onClick={close}>Cancel</button>
        {error instanceof ApiError && error.status === 409 && <button className="button secondary" type="button" onClick={reload}>Reload latest state</button>}
      </div>
    </form>
  </Dialog>
}
