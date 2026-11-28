export type Role = 'ADMIN' | 'PROCUREMENT' | 'REVIEWER' | 'SUPPLIER'
export type Workspace = { id: string; name: string; role: Role }
export type Supplier = { id: string; name: string; onboardingStatus: string }
export type Reviewer = { id: string; subject: string }
export type FactorCode = 'MISSING_EVIDENCE' | 'RECENT_EXPIRY' | 'REPEATED_REJECTION' | 'INACTIVE_ONBOARDING' | 'OPEN_ISSUES'
export type Policy = { version: number; name: string; steps: number; separationOfDuties: boolean; publishedAt: string; weights: Record<FactorCode, number> }
export type Step = { number: number; reviewerId: string | null; decision: string | null; reason: string | null; decidedBy: string | null; decidedAt: string | null }
export type Approval = { id: string; supplierId: string; supplierName: string; policyVersion: number; revision: number
  status: string; submittedBy: string; submittedAt: string; resolvedAt: string | null; steps: Step[]; canDecide: boolean }
export type Journey = { currentPolicyVersion: number | null; requests: Approval[];
  suspensions: { id: string; reason: string; suspendedAt: string; reinstatedAt: string | null; reinstatementReason: string | null }[]
  audit: { id: string; actorId: string; action: string; detail: string | null; timestamp: string }[] }
export type Eligibility = { organizationId: string; supplierId: string; evaluatedAt: string; policyVersion: number | null
  status: 'ELIGIBLE' | 'INELIGIBLE' | 'PENDING_REVIEW' | 'SUSPENDED'; eligible: boolean
  reasons: { code: string; requirementId: string | null; requirementName: string | null; explanation: string; remediation: string }[]
  evidence: { requirementId: string; name: string; documentId: string | null; state: string; expiresAt: string | null }[] }
export type Factor = { code: FactorCode; count: number; weight: number; points: number; explanation: string }
export type Assessment = { id: string | null; policyVersion: number; assessedAt: string; score: number; factors: Factor[] }
export type Risk = { current: Assessment | null; history: Assessment[] }

export const approvalRoot = '/v1/approvals'
export const orgPath = (org: string) => approvalRoot + '/' + encodeURIComponent(org)
export const supplierPath = (org: string, supplier: string) => orgPath(org) + '/suppliers/' + encodeURIComponent(supplier)
export const approvalUrl = (org: string, supplier?: string) => '/approvals/' + org + (supplier ? '/' + supplier : '')
export const json = (method: string, value: unknown) => ({ method, body: JSON.stringify(value) })
export const words = (value: string) => value.toLowerCase().replaceAll('_', ' ').replace(/^./, c => c.toUpperCase())
export const time = (value: string) => new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value))
export const factors: Record<FactorCode, string> = {
  MISSING_EVIDENCE: 'Missing evidence',
  RECENT_EXPIRY: 'Recent expiry',
  REPEATED_REJECTION: 'Repeated rejection',
  INACTIVE_ONBOARDING: 'Inactive onboarding',
  OPEN_ISSUES: 'Open evidence issues',
}
export const illustrativeWeights: Record<FactorCode, number> = {
  MISSING_EVIDENCE: 25, RECENT_EXPIRY: 15, REPEATED_REJECTION: 10, INACTIVE_ONBOARDING: 30, OPEN_ISSUES: 20,
}
