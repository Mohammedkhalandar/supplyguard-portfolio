# Milestone 6 final QA

**Status: OPEN.** This document records aggregate local and hosted evidence without publishing test account handles, credentials, local secret-store paths, or machine-specific artifact locations. Historical results below do not certify the current runtime or production readiness.

## Gate summary

| Gate | Status | Evidence and limits |
| --- | --- | --- |
| Backend and frontend regression | PASS (historical/CI) | Latest inspected main CI at `5912638` passed all five jobs. Backend reported 83 tests, 0 failures, 0 errors, 7 optional integration skips; frontend tests/build and security checks passed. |
| Flyway and CI recovery rehearsal | PASS (CI) | Run-scoped CI validated the current V1–V7 migration history and performed a disposable PostgreSQL backup/restore fixture check. This is not a production restore exercise. |
| Local S3-compatible storage + ClamAV | PASS (historical local QA) | Isolated Garage/PostgreSQL/ClamAV workflows verified private clean-document upload/download, matching SHA-256, EICAR rejection, anonymous and cross-tenant denial, and controlled local recovery. This does not verify a deployed provider. |
| Tenant isolation and bounded load | PASS (bounded local QA) | Ten distinct synthetic identities across two synthetic tenants were used for authorization checks; a short read workload completed 600/600 requests. Separate concurrent file-transfer checks covered clean scan, integrity, and denial paths. These are not production SLO evidence. |
| Resource sampler | PASS (bounded local QA) | A 30-second isolated run produced 31 snapshots / 93 service rows, no invalid or missing rows, and 984/998/1015 ms minimum/median/maximum intervals. It was an idle sample and not continuous monitoring under load. |
| Authenticated manual NVDA speech acceptance | BLOCKED | No directly observed, complete Speech Viewer transcript exists for supplier, reviewer, upload, risk, notifications, errors, and dialogs. Axe/DOM results are not a substitute. |
| Real external email delivery | OPEN | No authorized provider sender and test mailbox delivery receipt were verified. Sending defaults off. |
| Deployed-provider object storage | OPEN | Only local S3-compatible Garage verification is recorded. |
| Production release approval | OPEN | No production deployment, current-schema production rollback exercise, or release-owner sign-off is claimed. |

## Manual NVDA procedure

Use an authorized synthetic QA session in Chrome with NVDA Speech Viewer visible. Record only observed announcements and focus behavior; omit credentials, account handles, tokens, supplier personal details, and document contents.

Test keyboard-only navigation and reading order; supplier directory and form validation; reviewer queue and decision dialogs; document upload progress/status/errors; risk explanation; notification unread/read announcements; dialog initial focus, Tab/Shift+Tab containment, Escape, and focus restoration. For each item record action, actual spoken text, observed focus target, and PASS/FAIL/BLOCKED. If Speech Viewer cannot be observed or a role session is unavailable, keep that specific check BLOCKED.

## Evidence interpretation

- A successful CI run verifies the jobs and disposable services shown in that run; it does not authenticate a human browser.
- Local Garage is an S3-compatible test service, not a deployed AWS/S3 provider.
- ClamAV integration tests and EICAR fixture checks do not constitute production threat-detection certification.
- Bounded synthetic requests do not establish an approved production SLO.
- Keep Milestone 6 open until the mandatory external and manual acceptance gates are directly verified.
