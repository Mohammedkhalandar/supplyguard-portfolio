import { useEffect, useRef, useState, type FormEvent } from 'react'
import { Link, useParams } from 'react-router'
import { Download, FileCheck2, FileLock2, History as HistoryIcon } from 'lucide-react'
import { motion, useReducedMotion } from 'motion/react'
import { api } from '../suppliers/api'
import { Loading, Problem } from '../suppliers/ui'
import { useResource } from '../suppliers/useResource'
import { DocStatus } from './DocumentArea'
import { DocumentUpload } from './DocumentUpload'
import { date, detailApi, finishUpload, getContent, json, words, workspaceApi, type Detail, type Member, type Version } from './documentsApi'

const REVISABLE = new Set(['APPROVED', 'REJECTED', 'CHANGES_REQUESTED', 'REVOKED', 'UPLOAD_EXPIRED'])

export function DocumentReview({ member }: { member: Member }) {
  const { document } = useParams()
  return <Review key={member.id + '/' + document} member={member} document={document ?? ''} />
}

function Review({ member, document }: { member: Member; document: string }) {
  const path = detailApi(member.id, document)
  const result = useResource<Detail>(path)
  const [selected, setSelected] = useState<string>()
  const [showUpload, setShowUpload] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>()
  const [notice, setNotice] = useState('')
  const reduced = useReducedMotion()
  const back = <Link className="back-link" to={'/documents/' + member.id}>← Document center</Link>
  if (result.error) return <>{back}<Problem error={result.error} retry={result.reload} /></>
  if (!result.data) return <>{back}<Loading>Loading document and version history…</Loading></>
  const detail = result.data
  const current = detail.document.current
  const active = detail.versions.find(item => item.id === selected) ?? current
  const canRevoke = active.id === current.id && active.state === 'APPROVED' && (member.role === 'REVIEWER' || member.role === 'ADMIN')

  function saved(message: string) {
    setNotice(message)
    setShowUpload(false)
    result.reload()
  }

  async function retryValidation(session: string) {
    setBusy(true)
    setError(undefined)
    try {
      const next = await finishUpload(member.id, session)
      saved(next.document.current.state === 'VALIDATING' ? 'The file remains quarantined while the scanner is unavailable.' : 'Validation status updated.')
    } catch (failure) { setError(failure) } finally { setBusy(false) }
  }

  async function cancel(session: string) {
    setBusy(true)
    setError(undefined)
    try {
      await api(workspaceApi(member.id) + '/uploads/' + session, { method: 'DELETE' })
      saved('Upload discarded.')
    } catch (failure) { setError(failure) } finally { setBusy(false) }
  }

  return <section className="supplier-page document-page">{back}
    <header className="supplier-page-heading doc-heading">
      <div><p className="doc-kicker"><FileCheck2 size={17} aria-hidden="true" /> {detail.document.supplierName}</p>
        <h1>{detail.document.requirementName}</h1><p>{current.filename} · Current version {current.number}</p></div>
      <div className="button-row">
        <DocStatus value={detail.document.coverage === 'EXPIRED' ? 'EXPIRED' : current.state} />
        {member.role === 'SUPPLIER' && REVISABLE.has(current.state) &&
          <button className="button" onClick={() => setShowUpload(true)}>Upload new version</button>}
        {detail.resumeUpload && (current.state === 'DRAFT' || current.state === 'UPLOADED') && <button className="button"
          onClick={() => setShowUpload(true)}>Resume upload</button>}
      </div>
    </header>
    {notice && <p className="form-success" role="status">{notice}</p>}
    {error !== undefined && <Problem error={error} />}
    {detail.resumeUpload && current.state === 'VALIDATING' && <div className="card supplier-message">
      <p>The file is quarantined while validation is pending.</p>
      <button className="button secondary" disabled={busy} onClick={() => void retryValidation(detail.resumeUpload!.sessionId)}>Retry validation</button>
    </div>}
    {detail.resumeUpload && current.state === 'DRAFT' && !showUpload && <button className="button secondary" disabled={busy}
      onClick={() => void cancel(detail.resumeUpload!.sessionId)}>Discard draft</button>}
    <div className="doc-review-grid">
      <motion.section key={active.id} className="card doc-preview" initial={reduced ? false : { opacity: .7 }}
        animate={{ opacity: 1 }} transition={{ duration: .16 }} aria-labelledby="preview-title">
        <header><div><h2 id="preview-title">Document preview</h2><p>Version {active.number} · {active.filename}</p></div></header>
        {active.canPreview ? <Preview path={path + '/versions/' + active.id + '/content'} version={active} />
          : <div className="doc-preview-empty"><FileLock2 size={32} aria-hidden="true" /><h3>Preview unavailable</h3>
            <p>Content is available only after validation and with the appropriate workspace access.</p></div>}
      </motion.section>
      <div className="doc-review-side">
        <section className="card profile-panel">
          <h2>Version details</h2><DocStatus value={active.state} />
          <dl className="supplier-facts"><div><dt>Validation</dt><dd>{words(active.scanStatus)}</dd></div>
            <div><dt>Submitted</dt><dd>{date(active.createdAt)}</dd></div>
            <div><dt>Expiration</dt><dd>{active.expiresAt ? date(active.expiresAt) : 'No expiry recorded'}</dd></div></dl>
          {active.scanStatus === 'DEVELOPMENT_ONLY' && <p className="doc-notice">Development validation only. No malware scan was performed.</p>}
          {(active.canReview || canRevoke) && <DecisionForm key={active.id + active.state}
            path={path + '/versions/' + active.id + '/decisions'} revoke={canRevoke}
            saved={() => saved('Review decision recorded.')} />}
        </section>
        <section className="card profile-panel"><h2>Version history</h2>
          <ul className="doc-version-list">{detail.versions.map(item => <li key={item.id}>
            <button className="button secondary" aria-pressed={item.id === active.id} onClick={() => setSelected(item.id)}>
              Version {item.number} <DocStatus value={item.state} />
            </button></li>)}</ul>
        </section>
      </div>
    </div>
    <section className="card profile-panel"><header><div><h2>Compliance timeline</h2><p>Validation events, review comments and historical decisions.</p></div><HistoryIcon size={20} aria-hidden="true" /></header>
      <ol className="doc-timeline">{detail.history.map((item, index) => <li key={item.timestamp + item.versionId + index}>
        <strong>{item.action === 'REVIEW_DECISION' && item.newState ? words(item.newState) : words(item.action)}</strong>
        <span>Version {item.versionNumber} · {date(item.timestamp)}</span>
        {item.previousState && item.newState && <span>{words(item.previousState)} → {words(item.newState)}</span>}
        <span>{item.actorId ? 'Actor ' + item.actorId : 'System'}</span>
        {item.reason && <p>{item.action === 'VALIDATION_FINISHED' ? words(item.reason) : item.reason}</p>}
      </li>)}</ol>
    </section>
    {showUpload && <DocumentUpload org={member.id} supplier={detail.document.supplierId} requirement={detail.document.requirementId}
      initial={detail.resumeUpload ?? undefined} close={() => { setShowUpload(false); result.reload() }}
      completed={() => { setSelected(undefined); saved('New document version saved.') }} />}
  </section>
}

function DecisionForm({ path, revoke, saved }: { path: string; revoke: boolean; saved: () => void }) {
  const [decision, setDecision] = useState(revoke ? 'REVOKED' : 'APPROVED')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<unknown>()
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setBusy(true)
    setError(undefined)
    const fields = new FormData(event.currentTarget)
    try {
      await api(path, json('POST', { decision, reason: String(fields.get('reason')).trim(), validUntil: fields.get('validUntil') || null }))
      saved()
    } catch (failure) { setError(failure) } finally { setBusy(false) }
  }
  return <form className="supplier-form doc-form doc-decision" onSubmit={event => void submit(event)}>
    <h3>{revoke ? 'Revoke approval' : 'Review decision'}</h3>
    {!revoke && <label>Decision<select aria-label="Decision" value={decision} onChange={event => setDecision(event.target.value)}>
      <option value="APPROVED">Approve</option><option value="CHANGES_REQUESTED">Request corrections</option><option value="REJECTED">Reject</option>
    </select></label>}
    {decision === 'APPROVED' && <label>Valid through (UTC)<input type="date" name="validUntil" max="9999-12-31" /></label>}
    <label>Decision reason<textarea name="reason" required maxLength={2000} rows={3} /></label>
    {error !== undefined && <Problem error={error} />}
    <button className="button" disabled={busy}>{busy ? 'Saving…' : revoke ? 'Revoke approval' : 'Record decision'}</button>
  </form>
}

function Preview({ path, version }: { path: string; version: Version }) {
  const [loaded, setLoaded] = useState<{ blob: Blob; url: string }>()
  const [error, setError] = useState<unknown>()
  useEffect(() => {
    const abort = new AbortController()
    let url: string | undefined
    void getContent(path, abort.signal).then(blob => {
      if (!abort.signal.aborted) { url = URL.createObjectURL(blob); setLoaded({ blob, url }) }
    }, failure => { if (!abort.signal.aborted) setError(failure) })
    return () => { abort.abort(); if (url) URL.revokeObjectURL(url) }
  }, [path])
  if (error !== undefined) return <div className="doc-preview-empty"><Problem error={error} /></div>
  if (!loaded) return <div className="doc-preview-empty" role="status">Loading authorized preview…</div>
  return <div className="doc-preview-content">
    <a className="button secondary" href={loaded.url} download={version.filename}><Download size={17} aria-hidden="true" /> Download file</a>
    {loaded.blob.type === 'application/pdf' ? <PdfCanvas blob={loaded.blob} /> : <img src={loaded.url} alt={'Uploaded document ' + version.filename} />}
  </div>
}

function PdfCanvas({ blob }: { blob: Blob }) {
  const canvas = useRef<HTMLCanvasElement>(null)
  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    let active = true
    let cancelRender: (() => void) | undefined
    let destroy: (() => void) | undefined
    async function draw() {
      const [pdf, worker, data] = await Promise.all([
        import('pdfjs-dist'), import('pdfjs-dist/build/pdf.worker.min.mjs?url'), blob.arrayBuffer(),
      ])
      if (!active) return
      pdf.GlobalWorkerOptions.workerSrc = worker.default
      const task = pdf.getDocument({ data, useWasm: false, enableXfa: false, stopAtErrors: true })
      destroy = () => { void task.destroy().catch(() => undefined) }
      const document = await task.promise
      if (!active || !canvas.current) return
      setTotal(document.numPages)
      const selected = await document.getPage(page)
      if (!active || !canvas.current) return
      const target = canvas.current
      const natural = selected.getViewport({ scale: 1 })
      const viewport = selected.getViewport({ scale: Math.min(1.5, 900 / natural.width, 1200 / natural.height) })
      target.width = viewport.width
      target.height = viewport.height
      const render = selected.render({ canvas: target, viewport })
      cancelRender = () => render.cancel()
      await render.promise
    }
    void draw().catch(() => { if (active) setFailed(true) })
    return () => { active = false; cancelRender?.(); destroy?.() }
  }, [blob, page])
  if (failed) return <p role="alert">The PDF could not be rendered. The authorized download is still available.</p>
  return <><canvas ref={canvas} aria-label={'Rendered PDF page ' + page} />
    {total > 1 && <div className="button-row"><button className="button secondary" disabled={page === 1} onClick={() => setPage(page - 1)}>Previous page</button>
      <span role="status">{page} of {total}</span><button className="button secondary" disabled={page === total} onClick={() => setPage(page + 1)}>Next page</button></div>}
  </>
}
