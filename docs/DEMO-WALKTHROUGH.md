# Supplyguard — portfolio demo walkthrough

**Purpose:** a repeatable, role-based local demonstration for recruiters and engineering reviewers. This is an operator runbook, not evidence that the workflows were run today and not a production-readiness statement.

**Current evidence boundary:** the latest inspected main commit was `b8a8769`; its hosted Release checks completed successfully. During this preparation, the local frontend, QA API health route, Keycloak discovery endpoint, and ClamAV PING responded. The browser was signed out, so no authenticated business workflow or screenshot was captured. The default realm export contains no demo users. Container/project ownership could not be inspected from this shell because Docker CLI was unavailable here. Use the observed local values below only after confirming they still match your own isolated QA setup.

## Safety and roles

Use synthetic supplier names, contact details, and small synthetic PDFs only. Use an isolated disposable database, Keycloak realm, object bucket, and scanner. Do not attach to a shared staging or production database, realm, bucket, or Docker volume. Do not run `docker compose down -v`, prune resources, or reset data as part of this demo.

Prepare these least-privilege identities in the same synthetic tenant unless the scenario explicitly tests cross-tenant denial:

| Role | Purpose |
| --- | --- |
| Workspace administrator | Create supplier, compliance requirement, reviewer assignment, and approval policy |
| Supplier contact | Accept invitation, view only linked supplier data, upload evidence, respond to corrections |
| Reviewer | See assigned review work and record a document decision |
| Procurement user | View approval, eligibility, risk explanation, and operations data |

For isolation, prepare a second tenant with a separate supplier and a legitimate user from that tenant. Do not share credentials between identities. Store credentials in an approved local secret store; never paste them into the walkthrough, terminal transcripts, screenshots, URLs, or Git.

The repository's default Keycloak realm export has no users. Follow [Local setup](SETUP.md) to provision authorized synthetic memberships. Configure the browser client redirect and frontend issuer to the same realm. The default development ports are frontend `5173`, API `8080`, PostgreSQL `5432`, Keycloak `8081`; the previously used isolated QA endpoints were frontend `5173`, API `18088`, PostgreSQL `55448`, Keycloak `18091`, Garage `13910`, and ClamAV `13311`. These are historical endpoint values, not a promise that those services are running now. Confirm each address and resource ownership before use.

## Preflight (before the timed demo)

1. Start only the dedicated demo stack after checking project name, port bindings, volume names, and health. Keep all service ports loopback-only.
2. Confirm the frontend origin, Keycloak issuer/discovery response, API health, database migration status, and scanner readiness. Check that frontend OIDC issuer and backend accepted issuer agree.
3. Confirm the API is configured for the intended document adapter. A local Garage run is S3-compatible local testing, not a deployed-provider S3 test.
4. For a positive CLEAN workflow, use a real ClamAV daemon and wait for a loaded signature database. The development-only scanner validates format/hash but does not scan malware; do not present it as malware scanning.
5. Open the frontend and sign in normally as the administrator. Verify only synthetic data is present. Then use separate browser profiles or sign out and sign in normally when changing role. Do not retain tokens in notes.
6. Prepare a synthetic supplier company, one mandatory document requirement, a small harmless PDF, a reviewer membership, and an approval policy. If the environment is empty, create these during the walkthrough; otherwise use clearly labeled existing synthetic fixtures.
7. Keep an EICAR test upload optional and isolated. Use only the standard harmless EICAR test fixture. Never use actual malware or a real supplier document.

If any health, issuer, role, scanner, or storage precondition fails, pause at the relevant section and show the accurate unavailable/error state. Do not silently switch to a different backend or reuse shared staging.

## Timed walkthrough (about 15 minutes)

### 0:00–1:00 — Sign-in and tenant boundary

**Role:** administrator.

Sign in through the normal Keycloak OIDC flow. Point out the workspace selector and sidebar. Show the system status only as a health check; it does not prove all integrations are ready.

**Expected:** authenticated workspace navigation appears for the user's server-derived membership. An account without membership sees the unavailable/no-workspace state. Do not claim authentication merely because the public Command Center loads.

### 1:00–3:00 — Supplier onboarding and directory

**Role:** administrator.

Open **Suppliers**, choose **Add supplier**, and complete the three wizard stages with synthetic company/contact/profile data. Submit once. Return to the directory; search by the synthetic name, use an available filter or sort, then open the new supplier profile.

**Expected:** the supplier is persisted and appears in the tenant's directory and detail view. Invalid required fields are identified by the form. Do not claim invitation email delivery: invitation creation/preview is a local application flow and external delivery is a separate open release gate.

### 3:00–5:00 — Requirement and reviewer assignment

**Role:** administrator.

Open **Documents** and choose **Manage requirements**. Create one mandatory synthetic certificate/evidence requirement with a reasonable future expiry window. In the requirement/review controls, assign the authorized reviewer. Confirm the supplier and requirement are linked to the intended tenant.

**Expected:** the requirement appears in the document center and its coverage begins as missing. If role permissions prevent setup, stop and switch through a separately authorized administrator login; do not edit database rows to bypass the UI.

### 5:00–7:30 — Supplier submission and compliance review

**Role:** supplier contact, then reviewer.

Sign in as the supplier contact through Keycloak. Open **Documents**, select the linked supplier/requirement, upload the small synthetic PDF, and wait for the scan/status transition. Return as the reviewer, open **Documents → Review queue**, inspect the evidence metadata and record **Request corrections** with a concise synthetic reason.

**Expected:** the file is unavailable until the configured scanner accepts it. With ClamAV online and clean content, the scan should complete as CLEAN and the item should enter the review workflow. The reviewer sees only assigned/authorized work. Supplier contact should not see another tenant's documents. If scanner readiness fails, the upload remains unavailable/quarantined; stop claiming the positive scan scenario.

### 7:30–9:00 — Correction and approval

**Role:** supplier contact, then reviewer.

As supplier, replace the submitted version with a corrected synthetic fixture. As reviewer, reopen the item and record **Approve** (or demonstrate **Reject** instead, but do not apply both decisions to the same version). Point out the recorded state and audit/history panel.

**Expected:** the new version has its own status/checksum and the reviewer decision is recorded for that version. Approval of evidence is distinct from supplier approval and procurement eligibility.

### 9:00–11:30 — Approval, eligibility, and explainable risk

**Role:** administrator/procurement, then assigned reviewer.

Open **Approvals** and the synthetic supplier. If no current request exists, use **Request approval** under the current policy. Show the assigned stage/queue, then sign in as the reviewer and record the configured approval decision. Return as procurement/admin to inspect the supplier's approval timeline, **Procurement eligibility**, and **Supplier risk intelligence** explanation.

**Expected:** eligibility is deterministically evaluated from current policy/evidence and its reasons are visible; the risk panel describes an advisory score and contributing factors. Do not state that a risk score is a certification or that approval alone makes a supplier eligible. Policy weights are illustrative unless separately domain-validated.

### 11:30–13:00 — Operations and in-app notifications

**Role:** procurement or administrator.

Open **Command Center**. Show available tenant metrics, expiry alerts, risk distribution, activity, and a drill-down into a supplier. Open the notification inbox, mark one synthetic notification read, and verify the unread count changes.

**Expected:** dashboard values come from the authenticated API, and read state persists through the notification API. Email controls may show a local preview; that preview explicitly sends no email. Do not describe it as external delivery.

### 13:00–14:00 — Tenant isolation and role denial

**Role:** authorized user from tenant B, then (if available) a role lacking a permitted action.

Use an existing tenant-B account and request a known synthetic tenant-A supplier through normal UI navigation or the approved test client. Also try one action not permitted to the current role.

**Expected:** tenant-A private supplier/document information is not disclosed; the API denies the cross-tenant request (the implementation may intentionally return 403 or 404). The role-restricted operation is denied server-side. Never use a copied bearer token or change a user's membership to create this scenario.

### 14:00–15:00 — Close with engineering evidence and boundaries

Show the test/CI evidence available for the exact commit and identify the scope of each result. The latest main CI observed during runbook preparation was successful at commit `b8a8769`. Hosted CI is not a local end-to-end workflow demonstration.

State clearly: local Garage is not deployed cloud S3; mock/local email is not external delivery; automated axe/keyboard checks are not manual NVDA acceptance; bounded synthetic load is not a production capacity SLO. Production sign-off remains separate.

## Recovery and honest fallback

| Symptom | Safe recovery |
| --- | --- |
| Keycloak login loops or issuer error | Stop. Compare OIDC discovery `issuer`, frontend `VITE_KEYCLOAK_URL`, backend `SUPPLYGUARD_ISSUER`, browser client redirect URI, and the browser origin. Correct only the isolated demo configuration, then restart the affected local app if needed. Do not alter shared/production realm settings. |
| Empty supplier/work queue | Check active workspace/tenant, role membership, requirement, assignment, policy, and synthetic fixture setup. Create missing records through the authorized UI. Do not seed by weakening authorization or changing another tenant's records. |
| Upload stays pending/quarantined | Check ClamAV health/signature readiness, API logs for sanitized scanner errors, and storage connectivity. Treat the file as unavailable. Retry only after the underlying isolated service recovers. |
| Document becomes CLEAN only in development mode | Label it DEVELOPMENT_ONLY and skip the malware-scan success claim. Use the real scanner-backed environment for the scan demonstration. |
| API or database unavailable | Show the existing loading/error/retry state and stop mutating data. Restore only the dedicated demo service according to its runbook; never restart shared staging as a shortcut. |
| Garage/S3 unavailable | Do not fall back silently to local filesystem storage. Stop the S3-backed portion and state which adapter is active. |
| External email absent | Show the explicitly labeled local preview, which sends no message. Do not show a fabricated inbox receipt. |
| No authenticated session or role account | Stop at sign-in/setup. There are no public demo credentials; ask the workspace owner to provision authorized synthetic identities using the documented isolated setup. |
| No tenant-B identity | Mark the live cross-tenant browser scenario not run. Use previously recorded integration evidence only with its date/scope; do not improvise role changes. |

## Demo evidence worksheet

Complete only while observing the actual session. Never include credentials, access tokens, personal supplier data, or document content.

| Field | Record |
| --- | --- |
| Date and operator |  |
| Commit shown in checkout |  |
| Isolated environment/project name |  |
| Frontend origin and verified OIDC issuer |  |
| API/storage/scanner mode |  |
| Role scenario |  |
| Supplier creation | PASS / FAIL / NOT RUN + sanitized reference |
| Upload and scan | PASS / FAIL / NOT RUN; scanner status and document state |
| Reviewer decision | PASS / FAIL / NOT RUN + state |
| Approval and eligibility | PASS / FAIL / NOT RUN + reason summary |
| Operations and notification state | PASS / FAIL / NOT RUN |
| Tenant/role denial | PASS / FAIL / NOT RUN + HTTP status |
| Screenshots | filenames only; confirm no secrets/private data |
| Deviations/blockers |  |

Do not mark a scenario PASS because a route rendered, a fixture exists, a test passed, or an old screenshot is present. Record the date and evidence scope for each observed result.
