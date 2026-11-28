import { accessToken, ApiError, api } from '../suppliers/api'

export type Member = { id: string; name: string; role: 'ADMIN' | 'REVIEWER' | 'PROCUREMENT' | 'SUPPLIER' }
export type Supplier = { id: string; name: string }
export type Reviewer = { id: string; identity: string }
export type Requirement = { id: string; code: string; name: string; description: string; country: string | null;
  mandatory: boolean; enabled: boolean; validityDays: number | null; reviewerId: string; version: number }
export type State = 'DRAFT' | 'UPLOADED' | 'VALIDATING' | 'PENDING_REVIEW' | 'APPROVED' | 'REJECTED' | 'CHANGES_REQUESTED' | 'REVOKED' | 'UPLOAD_EXPIRED'
export type Coverage = 'MISSING' | 'PENDING' | 'VALID' | 'EXPIRED' | 'REJECTED' | 'CHANGES_REQUESTED' | 'REVOKED'
export type Version = { id: string; number: number; state: State; scanStatus: 'WAITING' | 'CLEAN' | 'DEVELOPMENT_ONLY' | 'FAILED' | 'BLOCKED';
  filename: string; contentType: string | null; sizeBytes: number; expiresAt: string | null; createdAt: string; canPreview: boolean; canReview: boolean }
export type Evidence = { id: string; supplierId: string; supplierName: string; requirementId: string;
  requirementName: string; coverage: Coverage; current: Version }
export type CoverageRow = { requirementId: string; requirementName: string; mandatory: boolean; documentId: string | null; coverage: Coverage }
export type History = { versionId: string; versionNumber: number; actorId: string | null; action: string;
  previousState: State | null; newState: State | null; reason: string | null; timestamp: string }
export type Upload = { sessionId: string; documentId: string; versionId: string; number: number; expiresAt: string }
export type Detail = { document: Evidence; versions: Version[]; history: History[]; resumeUpload: Upload | null }
export type Page = { items: Evidence[]; page: number; size: number; total: number }

export const root = '/v1/documents'
export const workspaceApi = (org: string) => root + '/' + encodeURIComponent(org)
export const detailApi = (org: string, doc: string) => workspaceApi(org) + '/inventory/' + encodeURIComponent(doc)
export const json = (method: string, value: unknown) => ({ method, body: JSON.stringify(value) })

export async function sendFile(path: string, file: File, onProgress: (progress: number) => void, signal: AbortSignal) {
  const token = await accessToken()
  await new Promise<void>((resolve, reject) => {
    const request = new XMLHttpRequest()
    const abort = () => request.abort()
    if (signal.aborted) { reject(new DOMException('Upload cancelled', 'AbortError')); return }
    request.open('PUT', '/api' + path)
    request.timeout = 90000
    request.setRequestHeader('Authorization', 'Bearer ' + token)
    request.setRequestHeader('Content-Type', 'application/octet-stream')
    request.upload.onprogress = event => {
      if (event.lengthComputable) onProgress(Math.round(event.loaded / event.total * 100))
    }
    request.onload = () => {
      if (request.status === 204) { resolve(); return }
      let message = 'The upload could not be saved. Try again.'
      try { message = JSON.parse(request.responseText).detail ?? message } catch { /* Keep the fallback. */ }
      reject(new ApiError(message, request.status))
    }
    request.onerror = request.ontimeout = () => reject(new ApiError('The connection was interrupted. Retry the upload.', 503))
    request.onabort = () => reject(new DOMException('Upload cancelled', 'AbortError'))
    request.onloadend = () => signal.removeEventListener('abort', abort)
    signal.addEventListener('abort', abort, { once: true })
    request.send(file)
  })
}

export async function getContent(path: string, signal: AbortSignal): Promise<Blob> {
  const token = await accessToken()
  const response = await fetch('/api' + path, { signal, cache: 'no-store', headers: { Authorization: 'Bearer ' + token } })
  if (!response.ok) {
    const problem = await response.json().catch(() => null)
    throw new ApiError(problem?.detail ?? 'The document preview is unavailable.', response.status)
  }
  return response.blob()
}

export function finishUpload(org: string, session: string) {
  return api<Detail>(workspaceApi(org) + '/uploads/' + session + '/finalize', { method: 'POST' })
}

export const words = (value: string) => value.toLowerCase().replaceAll('_', ' ').replace(/^./, char => char.toUpperCase())
export const date = (value: string) => new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value))
