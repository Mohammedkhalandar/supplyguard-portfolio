# Supplyguard — portfolio evaluation and demo guide

**Classification:** enterprise-style backend/full-stack portfolio project with substantial verified local and CI functionality. **Not production-approved.** This guide packages existing evidence; creating it does not constitute a new application test or accessibility audit.

## Public verification

The [public portfolio CI run at `410eff6`](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions/runs/46191967658) passed all five jobs. See [public Actions](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions) for current results.

## Recruiter / engineering-manager 10-minute review

| Time | What to examine | Engineering signal |
| --- | --- | --- |
| 0–2 min | Architecture, Keycloak login and workspace separation | OIDC, least-privilege roles, tenant data boundaries |
| 2–4 min | Supplier directory and onboarding / invitations | Persisted relational workflows, validation and identity linkage |
| 4–6 min | Compliance requirements and evidence review | Versioning, private document access, checksum/scanner safeguards and reviewer controls |
| 6–8 min | Approval timeline, suspension, risk and procurement eligibility | Policy state transitions, auditable decisions and explainability |
| 8–10 min | Operations dashboard, notifications, tests and CI | Derived metrics, retry-safe background work and verification discipline |

**Access prerequisite:** the repository's default Keycloak realm does **not** include public/demo user accounts. Follow [local setup](SETUP.md) to provision authorized synthetic identities and memberships; do not publish passwords, tokens or customer data. An empty or signed-out dashboard is not evidence that authenticated functionality was tested.

## Developer reproduction

1. Clone with authorized GitHub access. Install Java 21, Maven 3.9+, Node.js 24+ and Docker Compose v2.
2. Start `docker compose up -d --wait`; confirm local Keycloak realm discovery at `http://localhost:8081/realms/supplyguard/.well-known/openid-configuration`.
3. Run `mvn -f backend/pom.xml spring-boot:run` and verify `http://localhost:8080/actuator/health`.
4. From `frontend`, run `npm ci`, `npm run dev`, then open `http://localhost:5173/`.
5. Provision only synthetic authorized identities using [SETUP](SETUP.md). If you change local ports, set the frontend `VITE_KEYCLOAK_URL` and backend issuer/API target appropriately **before starting/rebuilding**. The previous isolated QA environment (18091 Keycloak / 18088 API) is a different configuration from these defaults.
6. Validate tests with `mvn -f backend/pom.xml verify` and, from `frontend`, `npm test && npm run build`. Optional S3/ClamAV integrations require separate isolated services and otherwise skip; check the test summary.
7. Use the existing documented flows in [TESTING](TESTING.md) and [M6-FINAL-QA](M6-FINAL-QA.md) for deeper functional evaluation.

Avoid destructive Docker cleanup, using real supplier documents, enabling external email, or deploying paid cloud resources for a basic recruiter demo.

## Evidence ledger — do not merge distinct scopes

| Evidence | Observed outcome | What it does NOT prove |
| --- | --- | --- |
| Hosted Release checks on baseline `9fa94e7` (historical private-repository run 46175229996; not publicly accessible) | All five jobs succeeded; 76/83 backend tests passed, 7 optional S3/ClamAV skipped, 0 failed; frontend 15/15, production build, audit and OSV passed | Optional integration tests ran in hosted CI; production deployment |
| Prior isolated local Garage/ClamAV verification | 83/83 backend tests previously passed with services configured; Flyway V1–V7 | Provider-hosted bucket/scanner configuration |
| Local frontend regression | 15/15 tests, TypeScript check and Vite build passed (separate report) | Actual NVDA spoken output |
| Local bounded synthetic load | Ten distinct QA identities validated; a short, limited read-only API load passed | Production SLO, capacity benchmark, deployed traffic or long-duration stability |

## Portfolio-ready vs production-approved

**Portfolio-ready** means the application and its verified engineering capabilities can be demonstrated honestly in a controlled local environment, with setup instructions, test evidence and a transparent limitations list. It is **not a separate production acceptance sign-off**, and it does not imply the demo was rerun by the author of this guide.

The following production release gates stay open:

- **NVDA:** current desktop automation sessions did not retain an observable authenticated application and Speech Viewer; no actual complete speech transcript exists. A human-led, role-by-role acceptance log is required.
- **External email:** implementation and local mock tests exist, but no authorized provider credentials, verified sender, consented recipient or actual external receipt were tested. Sending defaults off.
- **Cloud S3:** private-bucket infrastructure templates and local Garage/ClamAV QA exist, but no remote bucket/role integration test took place.
- **Recovery and sign-off:** earlier restore exercise covered an older migration fixture, not current-schema production rollback. A release owner has not approved production launch.

These are tracked in the original private repository as Milestone 6 issue #2 and external email issue #3. See [release verification](RELEASE.md) for the documented gates; do not close them without satisfying the original acceptance conditions.

## Suggested resume description (accurate and bounded)

> Built Supplyguard, a multi-tenant supplier compliance platform using Java 21, Spring Boot, PostgreSQL/Flyway, Keycloak and React/TypeScript. Implemented supplier onboarding, private versioned evidence review, staged approvals, explainable procurement risk, and auditable notifications. Validated authorization boundaries and isolated Garage/ClamAV integration locally; maintained CI regression, build and security checks.

Do not claim production-scale deployment, real external email delivery, deployed AWS S3, or fully passed NVDA/WCAG acceptance without additional evidence.
