# Testing

This page describes repeatable checks and summarizes verified evidence. Local integration results are historical and should not be mistaken for a test of the current machine or a production deployment.

## Local checks

Use Java 21, Maven 3.9+, Node.js 24+, and npm. For Docker-backed checks, use an isolated project and database. Set the required local-only credentials in an ignored `.env` as described in [Local setup](SETUP.md); never reuse staging or production credentials.

From the repository root:

```sh
docker compose config --quiet
mvn -f backend/pom.xml verify
```

From `frontend`:

```sh
npm ci
npm test
npm run build
npm audit --audit-level=high
```

The Maven suite exercises PostgreSQL-backed HTTP and domain workflows when `SUPPLYGUARD_TEST_DB_URL` points to a disposable database. It covers OIDC resource-server behavior, tenant and role authorization, supplier workflows, document validation and review, approval transitions and concurrency, risk/eligibility, notifications, and email outbox behavior. Optional S3/ClamAV tests are skipped unless isolated integration services are configured.

The frontend suite covers application navigation, supplier/document/approval/operations interactions, error states, and accessibility-related semantics. TypeScript and the production build are separate checks. Automated axe/DOM checks are not manual screen-reader acceptance.

## Hosted verification

The [public portfolio CI run at `1073e50`](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions/runs/46198583257) passed all five jobs. See [public Actions](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions) for newer revisions.

Historical private-repository Release checks at commit `5912638` recorded the following:

- Private-repository run 46181407846 (not publicly accessible) passed all five jobs.
- Backend Maven verification reported 83 tests, 0 failures, 0 errors, and 7 optional skips.
- Frontend tests/build, dependency security, and PowerShell sampler checks passed.
- CI starts a run-scoped PostgreSQL/Keycloak Compose environment and validates migration history plus a disposable backup/restore rehearsal.

Always check the public Actions page for the exact revision being evaluated. CI success does not exercise locally configured S3/ClamAV services or authenticate a human browser session.

## Previously verified isolated integration evidence

Prior local QA recorded:

- A real Keycloak Authorization Code + PKCE session against an isolated local environment completed clean document upload, ClamAV CLEAN scanning, authorized download with matching SHA-256, EICAR blocking, and anonymous/cross-tenant denial.
- PostgreSQL-backed S3/ClamAV integration suites passed when run against isolated local Garage, PostgreSQL, and ClamAV services. These results demonstrate the local adapter/integration path only; they do not verify a deployed cloud bucket.
- A bounded synthetic API workload used ten distinct authorized identities across two synthetic tenants. The short read-only workload reported 600/600 successful requests; a separate small file-transfer check confirmed checksum and access-control behavior. These measurements are local QA evidence, not production SLOs or capacity guarantees.
- The resource sampler recorded approximately one-second snapshots in a bounded isolated run. This was not concurrent production-like monitoring.

Do not reuse old evidence as a current runtime check. No account handles, credential material, local secret-store paths, browser profiles, or customer data belong in this document.

## Remaining release gates

- Manual NVDA speech output and role-by-role focus announcements have not been independently accepted.
- External email delivery has not been tested with an authorized provider and mailbox; sending remains disabled by default.
- Deployed-provider S3 has not been verified; local Garage is not equivalent to a cloud deployment.
- Production deployment, production restore/rollback, load/SLO acceptance, and release-owner sign-off remain separate gates.

See [Milestone 6 final QA](M6-FINAL-QA.md), [Release](RELEASE.md), and [Portfolio](PORTFOLIO.md) for scope and limitations.
