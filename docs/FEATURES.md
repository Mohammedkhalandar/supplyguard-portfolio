# Feature status — portfolio view

This page summarizes **implemented functionality** based on the source tree and project QA records; it does not claim every path was re-exercised in this documentation update. For verification details see [Testing](TESTING.md), [Milestone 6 QA](M6-FINAL-QA.md), and [Portfolio demo](PORTFOLIO.md).

| Area | Implemented capability | Validation boundary |
| --- | --- | --- |
| Identity and access | Keycloak/OIDC login, role-scoped endpoints, multi-tenant memberships | Local real-identity and API authorization checks; no production identity deployment |
| Supplier onboarding | Directory, search/filter, registration wizard, profile edits and one-time invitations | Verified in prior local browser/API tests; preview invitation does not imply sent email |
| Compliance documents | Requirements, private uploads, evidence versions, reviewer corrections/approval, preview and expiry | Prior local filesystem and isolated Garage/ClamAV tests; cloud-provider deployment not verified |
| Approvals and procurement | Assigned/staged decisions, suspension/reinstatement, eligibility and risk explanations | Prior local browser/API tests |
| Operations | Persisted metrics, command dashboard, in-app notifications, retry/reconciliation flows | Prior local tests; notification inbox is distinct from external email |
| External email | Consent checks, transactional outbox, Resend adapter, retries, localization, signed feedback and suppression | Code and local tests only; delivery disabled by default and no real receipt recorded |
| Frontend interaction | Responsive React/TypeScript shell, dark/light themes, keyboard-oriented flows and automated frontend regression | Automated tests/build passed; authenticated NVDA speech acceptance **blocked** |

## Verification summary

- Baseline `9fa94e7` hosted checks: backend 83 run (76 pass, 7 optional S3/ClamAV skipped), frontend 15 tests, TypeScript/build, npm audit, OSV, and PowerShell checks passed. [Exact run](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/46175229996).
- Separate isolated local backend verification previously ran all 83 tests including Garage/ClamAV; it is not proof of remote S3 readiness.
- PostgreSQL migrations V1–V7 were verified in hosted CI.
- Production NVDA acceptance, real email delivery, provider-hosted S3, current-schema recovery and sign-off remain **OPEN**.

Do not label this application production-ready, WCAG-certified, or verified at production scale.
