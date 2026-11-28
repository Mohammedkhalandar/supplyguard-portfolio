import { keycloak } from './auth'

export type Workspace = { id: string; name: string; role: string; canManageSuppliers: boolean }
export type Status = 'ACTIVE' | 'INACTIVE'
export type Draft = { name: string; contactEmail: string; country: string }
export type Supplier = Draft & { id: string; status: Status; version: number; createdAt: string; updatedAt: string }
export type SupplierPage = { items: Supplier[]; page: number; size: number; total: number }
export type Invitation = { id: string; email: string; expiresAt: string; acceptedAt: string | null }
export type CreatedInvitation = {
  invitation: Invitation
  localEmailPreview: { to: string; subject: string; body: string; acceptanceUrl: string }
}

export class ApiError extends Error {
  constructor(message: string, readonly status: number, readonly fields?: Record<string, string>) { super(message) }
}

export async function accessToken() {
  try {
    await keycloak.updateToken(30)
  } catch {
    throw new ApiError('Your session has ended. Sign in to continue.', 401)
  }
  if (!keycloak.token) throw new ApiError('Sign in to continue.', 401)
  return keycloak.token
}

export async function api<T>(path: string, options: RequestInit = {}): Promise<T> {
  const token = await accessToken()
  const headers = new Headers(options.headers)
  headers.set('Authorization', 'Bearer ' + token)
  headers.set('Accept', 'application/json')
  if (options.body) headers.set('Content-Type', 'application/json')
  const response = await fetch('/api' + path, { ...options, headers, cache: 'no-store' })
  if (!response.ok) {
    const problem = await response.json().catch(() => null)
    throw new ApiError(problem?.detail ?? (response.status === 401
      ? 'Your session has ended. Sign in to continue.' : 'The request could not be completed.'), response.status, problem?.fields)
  }
  return (response.status === 204 ? undefined : await response.json()) as T
}

export function suppliersApi(org: string) {
  return '/organizations/' + encodeURIComponent(org) + '/suppliers'
}
