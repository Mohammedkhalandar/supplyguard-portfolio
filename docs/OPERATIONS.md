# Operations Command Center

The authenticated Command Center is under `/operations`. Workspace employees can read analytics. Supplier contacts see their own notification inbox. Workspace membership comes from the signed Keycloak issuer and subject.

## Metrics

| View | Definition |
| --- | --- |
| Eligible, ineligible, suspended, pending eligibility | Mutually exclusive current classifications. PostgreSQL applies active approval policy, onboarding status, suspension and the document coverage expression used by the eligibility API. |
| Pending approvals | Pending requests under the latest policy, including stages with no reviewer. |
| Overdue approvals | Current pending requests submitted at least seven days ago. Seven days is an operational default, not a validated service-level agreement. |
| Missing evidence | Enabled, applicable mandatory requirement and supplier pairs with no submitted current evidence. |
| Expired evidence | Current mandatory evidence with a past approval and an elapsed expiry. |
| Expiring certificates | Current approved and trusted mandatory evidence within the selected 7, 30, 60 or 90-day window. The API accepts 1–90 days. |
| Reviewer workload | Next undecided stages grouped by assigned reviewer ID, with a separate unassigned bucket. |
| Recorded risk | Latest recorded assessment per supplier grouped into 25-point numeric bins. These are display bins. |
| Risk activity | Actual assessment snapshots recorded on each UTC date in the last 30 days. Days without records are omitted. |
| Audit activity | Timestamped records from supplier, approval and document audit tables. Actor IDs identify workspace users. System events have no actor. |

The overview uses a repeatable-read snapshot and set-based joins. It does not call the per-supplier eligibility endpoint in a loop. Applicable requirement evaluation scales with suppliers multiplied by their applicable mandatory requirements. Large workspaces may eventually need measured indexing and precomputation. Current dashboards, drill-downs, and the eligibility service read PostgreSQL directly. The activity and drill-down APIs use bounded offset pagination. Each page is a fresh snapshot, so concurrent inserts can shift pages.

## Notifications

Flyway V5 adds durable jobs, attempt history and a recipient inbox. PostgreSQL triggers enqueue reviewer assignments, approval decisions, correction requests, supplier suspensions, and supplier invitation creation in the transaction that produced the event. Invitation monitoring informs workspace employees. The existing manual supplier invitation link remains the route for delivering the invitation to an external recipient.

A scheduled monitor checks current approved mandatory evidence for the 30-day threshold and expiry. Its key includes the document version, expiry timestamp, event type and recipient. Repeated runs generate one job per threshold and recipient. The worker locks up to 20 ready jobs using `SKIP LOCKED`, rechecks the recipient's membership and role, and writes the inbox row with a unique job key. Delivery and attempt accounting commit together. Temporary database errors on inbox writes roll back to a savepoint. Retries wait 30, 60, 120 and 240 seconds before the remaining attempts. Five failed attempts produce `DEAD`. Revoked audience access results in `CANCELLED`. A restarted worker can claim durable pending jobs.

Admin delivery endpoints expose status and attempts for the current tenant. The inbox rechecks current role and supplier links on every read and acknowledgement. Templates use fixed, generic messages. They omit private document contents, reasons, credentials, and invitation tokens. Local email preview renders the same message in the browser. Actual email delivery remains pending.

Scheduled notices provide reminders. Procurement eligibility independently uses the PostgreSQL snapshot time and document expiry, so a stopped or delayed worker cannot extend validity.

### Optional external email

External delivery is disabled unless `SUPPLYGUARD_EMAIL_ENABLED=true`. A user may opt in only with a signed OIDC `email_verified=true` claim; the address is taken from that identity claim, is never accepted from the request body, and workspace membership is checked server-side. Opt-out cancels pending sends. Resend callbacks require the raw-body Svix HMAC signature and a five-minute timestamp window. Permanent bounces, complaints, and provider suppressions create a global keyed HMAC suppression entry; transient bounces do not. Suppressed addresses cannot re-enroll. Templates contain generic status text and an application link, with English and Spanish selected from the signed `locale` claim. The webhook ledger stores message ID, event type and timestamp only, never the body or address. Terminal outbox rows, attempts (by cascade), and webhook event IDs are purged after the configured 365-day default (30–3650 days); suppression hashes remain while suppressed. Rotate the suppression key only with a coordinated migration because it is also the address lookup key.

Before enabling production delivery, configure provider credentials, a verified sender, the signed webhook secret, a stable suppression key of at least 32 bytes, and an HTTPS application URL. No production sender or mailbox was configured or tested in local verification.

Members can inspect or change their email preference from the authenticated Notifications dialog. It uses the verified identity email and never displays or accepts an address in the preference form. When the environment has delivery disabled, the control says that saving consent will not send mail.
