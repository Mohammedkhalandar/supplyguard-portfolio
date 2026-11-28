import { useEffect, useRef, useState } from 'react'
import { motion, useReducedMotion } from 'motion/react'
import { CloudUpload } from 'lucide-react'
import { ApiError, api } from '../suppliers/api'
import { Dialog, Problem } from '../suppliers/ui'
import { finishUpload, json, sendFile, workspaceApi, type Detail, type Upload } from './documentsApi'

const MAX = 10 * 1024 * 1024

export function DocumentUpload({ org, supplier, requirement, initial, close, completed }: {
  org: string; supplier: string; requirement: string; initial?: Upload; close: () => void; completed: (detail: Detail) => void
}) {
  const [file, setFile] = useState<File>()
  const [session, setSession] = useState<Upload | undefined>(initial)
  const [progress, setProgress] = useState(0)
  const [stage, setStage] = useState('')
  const [busy, setBusy] = useState(false)
  const [dragging, setDragging] = useState(false)
  const [error, setError] = useState<unknown>()
  const [bytesStored, setBytesStored] = useState(false)
  const request = useRef<AbortController | undefined>(undefined)
  const reduced = useReducedMotion()
  useEffect(() => () => request.current?.abort(), [])
  const endpoint = (id: string) => workspaceApi(org) + '/uploads/' + id

  function choose(selected?: File) {
    if (!selected) return
    setError(undefined)
    if (selected.size < 1 || selected.size > MAX) {
      setError(new ApiError('Choose a file between 1 byte and 10 MiB.', 400))
      return
    }
    setFile(selected)
    setProgress(0)
  }

  async function upload() {
    if (!file) return
    setBusy(true)
    setError(undefined)
    request.current = new AbortController()
    try {
      let current = session
      if (!current) {
        setStage('Calculating file checksum')
        const bytes = await file.arrayBuffer()
        const hash = await crypto.subtle.digest('SHA-256', bytes)
        const sha256 = Array.from(new Uint8Array(hash), value => value.toString(16).padStart(2, '0')).join('')
        current = await api<Upload>(workspaceApi(org) + '/suppliers/' + supplier + '/requirements/' + requirement + '/uploads',
          json('POST', { filename: file.name, sizeBytes: file.size, sha256 }))
        setSession(current)
      }
      if (!bytesStored) {
        setStage('Uploading to quarantine')
        await sendFile(endpoint(current.sessionId), file, setProgress, request.current.signal)
        setBytesStored(true)
      }
      setStage('Validating document')
      const detail = await finishUpload(org, current.sessionId)
      completed(detail)
    } catch (failure) {
      setError(failure)
    } finally {
      setBusy(false)
    }
  }

  async function discard() {
    if (!session) { close(); return }
    setBusy(true)
    setError(undefined)
    try {
      await api(endpoint(session.sessionId), { method: 'DELETE' })
      close()
    } catch (failure) { setError(failure) } finally { setBusy(false) }
  }

  return <Dialog title="Upload evidence" close={() => { if (!busy) void discard() }}>
    <p>PDF, PNG or JPEG up to 10 MiB. Files stay in quarantine until their format, checksum and scan status are checked.</p>
    {initial && <p>To resume this upload, choose the same file. Discard the session to use a different file.</p>}
    <motion.div className={'doc-drop ' + (dragging ? 'active' : '')}
      animate={reduced ? undefined : { scale: dragging ? 1.015 : 1 }} transition={{ duration: .16 }}
      onDragOver={event => { event.preventDefault(); if (!busy && !bytesStored) setDragging(true) }}
      onDragLeave={() => setDragging(false)} onDrop={event => {
        event.preventDefault(); setDragging(false)
        if (!busy && !bytesStored) choose(event.dataTransfer.files[0])
      }}>
      <CloudUpload size={26} aria-hidden="true" />
      <label>Choose a file or drop it here
        <input type="file" accept=".pdf,.png,.jpeg,.jpg,application/pdf,image/png,image/jpeg" disabled={busy || bytesStored}
          onChange={event => choose(event.target.files?.[0])} />
      </label>
      {file && <span>{file.name}</span>}
    </motion.div>
    {stage && <div className="doc-upload-progress"><p role="status">{stage}</p><progress aria-label="Upload progress" value={progress} max={100} /></div>}
    {error !== undefined && <Problem error={error} />}
    <div className="button-row">
      <button className="button" disabled={!file || busy} onClick={() => void upload()}>{error !== undefined ? 'Retry upload' : 'Upload and validate'}</button>
      <button className="button secondary" disabled={busy} onClick={() => void discard()}>{session ? 'Discard upload' : 'Cancel'}</button>
    </div>
  </Dialog>
}
