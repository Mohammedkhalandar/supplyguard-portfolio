# Implementation plan

| Milestone | Acceptance criteria |
| --- | --- |
| 1. Foundation | Frontend tests and production build pass. Backend builds and starts against PostgreSQL. Flyway applies V1. Health and authentication behavior are exercised. Compose, responsive shell, and basic CI checks are verified. |
| 2. Supplier onboarding | Authorized users register and invite suppliers. The directory, profile, and onboarding flow persist data and pass tenant isolation tests. |
| 3. Compliance documents | Authorized uploads, versions, requirements, and review work with object storage. Invalid and unauthorized access is tested. |
| 4. Approvals and eligibility | State transitions are authorized and safe under concurrency. Eligibility reflects current policies, document validity, and suspension. Audit and rules tests pass. |
| 5. Dashboard and operations | Dashboard metrics and risk views derive from persisted events. Reminders, notification retries, and filtering are exercised. |
| 6. Quality and deployment | Regression, accessibility, security, and performance checks pass. Deployment guidance and clearly identified demo fixtures are verified. |

Milestone 1 is conditionally approved. Hosted GitHub Actions previously passed on the private repository. Milestones 2–5 were verified locally. Milestone 6 local staging passed. Release sign-off remains open.

## Milestone 1 verification

- Passed locally. Frontend clean install and production build, seven frontend tests, backend packaging, five backend HTTP tests, Flyway V1 on an isolated PostgreSQL 16 database, and live dashboard-to-API health.
- Restarted isolated PostgreSQL and verified that an organization row and Flyway history persisted. The API recovered after the database restarted.
- Passed in Chrome. Light and dark themes at 1440px, 768px, 390px, and 360px. Verified keyboard focus and activation, reduced motion, loading, error recovery, and horizontal fit.
- Passed with standalone Keycloak 26.7.4. Browser login and Authorization Code with PKCE, valid bearer access, anonymous rejection, deny-by-default routing, invalid signature and malformed token rejection, expiration, issuer and audience validation, and browser CORS.
- Compose configuration passed using standalone Compose. Milestone 6 subsequently verified local PostgreSQL and Keycloak containers, controlled restarts, and named-volume persistence. The backend and frontend ran on the Windows host.

## Milestone 2 verification

- Local builds passed. PostgreSQL integration tests covered creation, authentication, role restrictions, tenant isolation, duplicate names, invalid input, concurrent updates, listing, and invitation expiry and one-time acceptance. Flyway applied V2 to the existing V1 database without changing the V1 checksum.
- Chrome with real Keycloak accounts verified the registration wizard, profile editing, directory search and filters, and a verified contact accepting a one-time invitation in a separate session. An independent workspace account could not open the profile. After Spring Boot restarted, the signed-in user could reopen the edited profile and see the accepted invitation.
- The local invitation preview generates a real link for manual testing. Email delivery is pending. Docker runtime and hosted CI remain the carried-over infrastructure blockers.

## Milestone 3 verification

- Flyway V3 applied to the existing local database. The V1 and V2 checksums were unchanged.
- Real Keycloak accounts in Chrome exercised requirement setup, linked-supplier submission, assigned review, private PDF preview and download, correction, revision, approval, and historical access. Procurement could monitor metadata and expiry without file access. A separate tenant could not open the document. Desktop, tablet, and mobile layouts were checked.
- PostgreSQL and the private filesystem were verified in the full workflow. The Java S3 adapter passed a signed write, read, and delete round trip against a local S3 emulator.
- The browser run used the explicit development validation gate. Live ClamAV scanning and deployment against a real S3 service remain unverified. Docker runtime, hosted GitHub Actions, and actual email delivery remain open.

## Milestone 4 verification

- Flyway V4 applied on the existing local database and on a fresh PostgreSQL test database. Previously applied checksums remained unchanged.
- Maven verify passed 48 tests, including 15 approval tests. The clean frontend build and seven frontend tests passed.
- Chrome with real Keycloak identities verified policy publication, evidence upload and review through the explicit local validation gate, two assigned approval decisions, procurement eligibility, suspension, reinstatement, revocation, tenant denial, and persistence after an API restart. Desktop, tablet, mobile, keyboard interaction, reduced motion, and eligibility error recovery were exercised.
- Live ClamAV scanning, deployed S3 verification, Docker runtime, hosted GitHub Actions, and actual email delivery remain open.

## Milestone 5 verification

Locally complete on 2026-11-21. See [the acceptance evidence](TESTING.md#milestone-5-acceptance-evidence).

## Milestone 6 implementation plan

1. Establish a repeatable clean-environment runbook and confirm access to Docker, hosted CI, a live ClamAV service, private object storage, and an authorized mail relay.
2. Run the existing regression suite in CI and add release gates for migration validation, container health, restart recovery, tenant isolation, and background job delivery.
3. Audit critical journeys for keyboard and assistive-technology access. Measure dashboard and document-preview performance and review authentication, tenant boundaries, secrets, and storage permissions.
4. Verify backup and restore, deployment and rollback instructions, and clearly identified demo fixtures in an authorized environment before release sign-off.

Local release checks are recorded in the [release verification runbook](RELEASE.md) and [Milestone 6 evidence](TESTING.md#milestone-6-acceptance-evidence). Local Garage coverage now includes the real Keycloak PKCE Chrome upload, ClamAV clean/EICAR decisions, tenant authorization, and persistence across a controlled restart; see [S3 verification evidence](TESTING.md#s3-compatible-storage-verification--2026-11-24) and [real-token browser evidence](TESTING.md#real-keycloak--garage-browser-verification--2026-11-24). Hosted [Release checks run 45298682126](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/45298682126) passed for source commit `31d29457b51a08fabfba485f8b90a2d52d101da3`; optional S3/ClamAV checks remain local-only in that workflow. Milestone 6 remains open for deployed-provider storage, actual external email, screen-reader verification, and production-like load.

The [infrastructure recovery evidence](TESTING.md#milestone-6-infrastructure-recovery) records Docker availability and the GitHub release workflow status.

The [local staging evidence](TESTING.md#milestone-6-local-staging) records Docker recovery and the isolated staging gates. The [ClamAV verification](TESTING.md#milestone-6-clamav-verification) records local clean and EICAR scans through the document HTTP workflow. The 2026-11-24 follow-up verified the pinned 1.4.7 OCI image, real Keycloak-token browser upload, and API-level scanner outage/recovery. Hosted CI passed for the current release candidate. Release sign-off remains open for deployed object storage, actual email delivery, screen-reader verification, and production-like load.

The 2026-11-24 signed-out shell checks and the subsequent authenticated QA recovery are recorded in [testing evidence](TESTING.md#accessibility-and-load-follow-up--2026-11-24) and [the QA recovery follow-up](TESTING.md#qa-recovery-authenticated-accessibility-and-bounded-load--2026-11-24). Authenticated Chrome/axe checks and a bounded local load run passed; the 10 virtual clients reused one authorized identity, so distinct-user authentication load is still open. The updated QA evidence was pushed as commit `00827c4f926a09a61fa442d9ada505eec98f1e12` and passed hosted [Release checks run 45307400677](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/45307400677). NVDA manual verification, continuous peak-resource measurement, deployed-provider S3, and external email remain open. Do not close Milestone 6 until these gates have direct evidence.

The [final local QA plan](M6-FINAL-QA.md) records the manual NVDA checklist, isolated Garage/PostgreSQL/ClamAV load configuration, safe resource sampler, and current blockers. The dedicated loopback-only services have since started and backend verification passed 65/65 with real S3 and ClamAV; see [isolated service execution](TESTING.md#local-isolated-service-execution--2026-11-24). NVDA remains unavailable and ten distinct identities are not authorized, so no new manual screen-reader or distinct-user load result is claimed. Deployed-provider S3 and external email remain open.

The QA implementation commit `5046c04d89ff75d2cf872415908241cc193e22f2` passed hosted [Release checks run 45313134635](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/45313134635). This does not close the NVDA, distinct-identity load, deployed-provider S3, or external email gates.

### Milestone 6 final local QA update - 2026-11-28

### Email/security release follow-up - 2026-11-28

Local email feedback and production configuration guards are implemented in the current working tree, with V7 added without editing V1–V6. Fresh isolated QA PostgreSQL/Garage/ClamAV verification passed 83/83 backend tests with no skips; frontend passed 14/14, TypeScript/Vite production build passed, and Flyway applied/validated V1–V7. Email remains disabled by default. Actual provider delivery, deployed-provider S3, observed NVDA speech, hosted CI for these uncommitted changes, and production sign-off remain OPEN. Milestone 6 is not complete; the estimate remains 98% until required external and human-observed gates close.

The 2026-11-28 isolated QA addendum in [M6-FINAL-QA.md](M6-FINAL-QA.md#final-qa-addendum---2026-11-28) supersedes older statements that identity provisioning was not authorized and NVDA was absent. Ten synthetic identities were tested in a separate realm; a bounded authenticated API read load and full local Maven/frontend regressions passed. NVDA portable setup is verified, but screen-reader spoken-output checks remain pending. Effective resource sample cadence was about 3.2 seconds (not the planned one second), and S3-backed file transfers were not part of the load workload. Deployed-provider S3, external email, sustained production-like load, and full manual NVDA checks remain open. Milestone 6 is not complete and production readiness is not claimed.


Hosted Release checks for QA commit `0c0b02bdacaa3da45f52f247ddf57bd08edff298` passed on 2026-11-28: [run 46142222834](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/46142222834). Frontend tests/build, backend/PostgreSQL tests and API/Flyway smoke, Compose validation, and OSV dependency scan all passed.


The PowerShell supervisor for the 60-second resource run returned nonzero even though the sampler emitted its completion line and the CSV parsed with 19 timestamp groups. The reason for the supervisor exit discrepancy was not resolved. Treat the collected peaks as indicative, not as a completed one-second sampler gate; a short direct sampler smoke test completed with exit code 0.

### Final local QA update - 2026-11-28

The isolated backend suite passed 65/65 with Garage S3 and ClamAV configured; frontend passed 14/14 and production build passed. A real PKCE clean-document flow and tenant/anonymous download denials passed, but repeat upload was blocked by the expected `VERSION_IN_PROGRESS` guard. File-transfer load and true one-second resource sampling are not verified; the sampling repair did not pass smoke validation. NVDA spoken output remains pending. Hosted [Release checks run 46146674612](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/46146674612) passed for commit `35867c2`. Deployed-provider S3 and external email remain open. Milestone 6 stays OPEN; no production readiness claim.

### M6 final QA refresh - 2026-11-28

The bounded PKCE S3 transfer workload passed using ten existing synthetic identities: four concurrent clean uploads/downloads, two EICAR rejections, and 600 successful role-appropriate requests across a 10-user sustained phase and a 20-VU spike reusing the same ten users. The sampler now produces valid CSV and exits 0 in its direct smoke test, but measured Docker snapshot cadence is about 2.03 seconds; the one-second target remains open. NVDA Speech Viewer and authenticated manual speech checks remain pending. Backend 65/65, frontend 14/14, and production build passed. Physical Garage volume growth, deployed-provider storage, and external email remain open; Milestone 6 remains OPEN.

### Final M6 gate reconciliation - 2026-11-28

Local isolated OIDC/S3/ClamAV transfer evidence, 65/65 backend and 14/14 frontend regressions, production build, and hosted CI run 46149574509 (`1e236324`) are PASS. The sampler writes valid complete CSV without errors but misses the runbook's one-second cadence (measured median about 2.03 seconds), so cadence is OPEN. Actual authenticated NVDA speech output remains PENDING because Speech Viewer could not be observed and Chrome was signed out; no screen-reader success or defect is inferred. Physical Garage disk delta is not required by the documented runbook and was not measured. Deployed-provider S3, external email, and production sign-off remain OPEN. Milestone 6 is not complete.

### Manual NVDA verification status - 2026-11-28

The existing app origin was confirmed in Chrome, but the browser was signed out. NVDA ran and opened its menu, while Speech Viewer could not be targeted. No actual speech or authenticated supplier/reviewer/document/notification/risk/error/dialog flow was observed. All those manual flows remain BLOCKED pending human login through the authorized local credential workflow and direct Speech Viewer review. No defect was reproduced. The runbook's one-second sampler target remains unmet; deployed-provider S3, external email, and production sign-off remain OPEN. Milestone 6 is not complete.

### NVDA popup follow-up - 2026-11-28

NVDA's `Insert+N` menu opens, but Chrome-targeted arrow keys cannot operate its NVDA-owned Tools popup and no NVDA/Speech Viewer window is exposed to the automation session. Chrome remains signed out; no actual speech or authenticated flows were observed. Human-operated Speech Viewer checks remain BLOCKED. No app defect is established. Deployed S3, external email, the unmet one-second sampler target, NVDA manual verification, and production sign-off remain open.

### M6 final completion checkpoint - 2026-11-28

Sampler PR #1 passed local 30-second isolated validation at 984/998/1015 ms min/median/max with 31 samples, 93 service rows, and no invalid/missing rows, then passed hosted run [46155782466](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/46155782466) and merged as `b12e344`. External email is implemented locally behind `SUPPLYGUARD_EMAIL_ENABLED=false` by default, with verified tenant-bound recipient opt-in, transactional outbox, retry/idempotency handling, and local provider tests. Fresh-database V1-V6 Maven verify passed 72 tests (65 passed, 7 optional S3 skipped); frontend 14/14 and production build passed. Source commit `752cf21` passed hosted [Release checks run 46159618681](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/46159618681), including backend tests, migrations/API smoke, frontend, security, and sampler checks. Live email delivery and deployed-provider S3 were not configured. NVDA speech remains BLOCKED, and production sign-off is OPEN. Milestone 6 remains OPEN; estimated overall completion 98%, not 100%.

Email review follow-up: a consent race was corrected by locking the tenant/member preference and outbox rows through the bounded provider request and commit; a PostgreSQL concurrency regression covers opt-out during an active send. Full local Maven verify against a fresh DB plus isolated Garage and ClamAV passed 73/73 with no skips; Flyway V1-V6, S3/ClamAV HTTP integration, and Garage recovery passed. Frontend 14/14, clean-copy `npm ci`, production build, and npm audit (0 vulnerabilities) passed. No provider credentials/sender/mailbox are configured, no mail was sent, deployed-provider S3 remains unverified, and actual NVDA speech remains blocked. Milestone 6 and production sign-off remain OPEN; estimate 98%.
