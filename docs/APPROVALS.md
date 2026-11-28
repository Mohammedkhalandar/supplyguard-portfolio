# Approval, eligibility, and risk

## Approval states

An administrator publishes an immutable approval policy with one or two sequential stages. The active policy is the largest version in the workspace. The linked supplier contact, procurement user, or administrator can request approval for an active supplier. An administrator assigns each stage to a current workspace reviewer. Two-stage reviews require distinct reviewers. A separation-of-duties policy excludes the submitter and any linked supplier contact, even if their workspace role is reviewer.

| Current state | Action | Result |
| --- | --- | --- |
| No current request | Submit | Pending at stage one |
| Pending | Approve a nonfinal stage | Pending at the next stage |
| Pending | Approve the final stage | Approved |
| Pending | Reject | Rejected |
| Pending | Request changes | Changes requested |
| Rejected or changes requested | Resubmit with a new request key | A separate pending request and fresh assignments |
| Pending under an older policy | Publish a policy | Superseded in current views, with historical events retained |
| Active suspension | Reinstate that suspension | Re-evaluate with the current approval and evidence |

Suspension overlays approval and preserves previous decisions. Only administrators suspend and reinstate. Policy version, request revision, step ordering, active membership, and reviewer assignment are checked on every decision.

## Eligibility truth table

The API evaluates each request against a PostgreSQL repeatable-read snapshot with one transaction timestamp. Time is returned as an ISO UTC instant. The expiration boundary is inclusive. Evidence with `expires_at` at or before the evaluation timestamp is expired.

| Condition, in precedence order | Eligibility |
| --- | --- |
| Active suspension | SUSPENDED |
| Any blocking reason, including inactive onboarding, absent or stale policy approval, rejected approval, missing or invalid evidence | INELIGIBLE |
| Only pending approval or pending evidence | PENDING_REVIEW |
| Active onboarding, active policy approval, no suspension, and all applicable mandatory evidence current and valid | ELIGIBLE |

Current applicable requirements are enabled, mandatory, and either unrestricted by country or matched to the supplier's country. Only the latest version of each document counts. A revision, revocation, expiry, or change to an applicable requirement can change eligibility immediately. Publishing a policy requires a new approval. Older approvals remain historical. The shared document gate only trusts development-only evidence in the explicitly configured local development mode.

## Risk

The advisory score is `min(100, sum(factor count × configured weight))`. Factors count missing mandatory evidence, current mandatory evidence expired within 30 days, documents with at least two historical reviewer rejections, inactive onboarding, and current mandatory evidence with unresolved rejection, correction, or revocation. Default weights shown in the policy editor are illustrative. They require domain validation. There are no risk bands or automated risk-based procurement gates.

Each recorded snapshot stores the factor counts, weights, points, explanations, rule version, timestamp, and score. The workspace shows the live calculation separately from recorded snapshots. Eligibility and risk are calculated from PostgreSQL without a cache. Eligibility results are read on demand and are not persisted. An eligibility result describes the database snapshot at its timestamp. A later procurement transaction must evaluate its own current decision.

## Concurrency and retries

Policy publication locks the organization policy row and checks the expected version. Approval commands share that lock and serialize changes on the supplier or request row. A revision mismatch or attempt to decide out of sequence returns 409. A single decision per step is enforced by the database. Decision, policy, risk, and audit history are append-only.

Request creation, suspension, and risk recording accept a client-generated UUID as an idempotency key. Reinstatement targets a specific suspension so retrying a reinstatement cannot release a newer suspension. The browser retains an action key while retrying the same action.
