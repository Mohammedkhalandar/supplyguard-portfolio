# SUPPLYGUARD

[![CI](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions/workflows/ci.yml)

Supplyguard is a locally validated portfolio application for supplier compliance and procurement review. It demonstrates tenant-scoped workflows and security boundaries; it is **not production-approved**.

## Engineering review

- [10-minute portfolio review](docs/PORTFOLIO.md) — architecture, security boundaries and test evidence.
- [15-minute local demo](docs/DEMO-WALKTHROUGH.md) — synthetic supplier workflows and role-based verification.
- [Public CI runs](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions) — review checks for the exact revision.

## Capabilities

- Supplier onboarding, directory search, profiles, and invitation lifecycle.
- Tenant-scoped compliance requirements and private, versioned evidence.
- File integrity checks, ClamAV scanning integration, reviewer decisions, and expiry tracking.
- Sequential supplier approvals, reviewer assignment, suspension/reinstatement, and audit history.
- Explainable advisory risk and deterministic procurement eligibility.
- Operations metrics and persisted in-app notifications.
- Optional consent-aware email outbox; external delivery is disabled by default and has not been verified.

## Architecture and stack

```mermaid
flowchart TD
    U[Browser / React and TypeScript] -->|OIDC Authorization Code + PKCE| K[Keycloak]
    U -->|Bearer token / REST| A[Spring Boot modular monolith]
    A -->|Validate issuer and token| K
    A --> M[Server-side tenant membership and authorization]
    M --> W[Supplier, compliance, approval and risk workflows]
    W --> P[(PostgreSQL / Flyway)]
    W --> S[Private local or S3-compatible storage]
    W --> C[ClamAV integration when configured]
    W --> N[Audit and notification state]
    N --> P
```

Logical architecture; external storage and scanning depend on environment configuration.

| Layer | Technology |
| --- | --- |
| Web client | React, TypeScript, Vite, semantic HTML and responsive design tokens |
| API | Java 21, Spring Boot modular monolith, OIDC resource-server security |
| Identity | Keycloak with Authorization Code + PKCE |
| Persistence | PostgreSQL and forward-only Flyway migrations |
| Documents | Private local or S3-compatible adapter, checksum verification, ClamAV integration |
| Verification | Maven integration tests, Vitest, TypeScript/build checks, GitHub Actions and dependency scans |

The browser authenticates with Keycloak and calls the Spring API with an OIDC access token. The API derives organization membership from server-side data before accessing supplier or document resources. PostgreSQL stores workflow metadata and audit state; private object storage and the scanner gate document availability.

## Local development

Requirements: Node.js 24+, npm, Java 21, Maven 3.9+, Docker Engine, and Docker Compose v2.

1. Create `.env` from `.env.example` only if it does not already exist; preserve any existing local `.env`.
2. Set unique local-only `POSTGRES_PASSWORD` and `KEYCLOAK_ADMIN_PASSWORD` values. Compose refuses to start with either value blank. Do not reuse another environment's credentials; `.env` is ignored by Git.
3. Start the local dependencies and verify configuration:

```sh
docker compose config --quiet
docker compose up -d --wait
```

4. Export the same database environment for the separately launched API process, then run Spring Boot. Compose's `.env` is not automatically exported to Maven.

PowerShell (create the file only when absent):

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
Get-Content .env | Where-Object { $_ -match '^\s*([^#][^=]*)=(.*)$' } | ForEach-Object {
  [Environment]::SetEnvironmentVariable($Matches[1].Trim(), $Matches[2].Trim(), 'Process')
}
$env:SUPPLYGUARD_DB_URL = 'jdbc:postgresql://localhost:5432/supplyguard'
mvn -f backend/pom.xml spring-boot:run
```

POSIX shell (create the file only when absent):

```sh
test -e .env || cp .env.example .env
set -a
. ./.env
set +a
export SUPPLYGUARD_DB_URL=jdbc:postgresql://localhost:5432/supplyguard
mvn -f backend/pom.xml spring-boot:run
```

In another terminal:

```sh
cd frontend
npm ci
npm run dev
```

Open [http://localhost:5173](http://localhost:5173). The default realm has no demo users. Use [local setup](docs/SETUP.md) to create authorized synthetic identities and memberships. Do not use real supplier records. The default scanner is disabled; only demonstrate a CLEAN scan when an isolated real scanner is configured and healthy. Development-only validation is not malware scanning.

## Tests

From the repository root:

```sh
mvn -f backend/pom.xml verify
docker compose config --quiet
```

From `frontend`:

```sh
npm ci
npm test
npm run build
npm audit --audit-level=high
```

See [Testing](docs/TESTING.md) for scope and historical evidence, [Portfolio](docs/PORTFOLIO.md) for a concise engineering review, and the [15-minute demo walkthrough](docs/DEMO-WALKTHROUGH.md) for role prerequisites, expected outcomes, and recovery steps.

## Application screenshots

Captured with normal Keycloak Authorization Code + PKCE sign-in against an isolated local QA realm, disposable PostgreSQL database, local document storage, and synthetic portfolio records. Synthetic account identifiers are redacted. No invitation or external email was sent. These images demonstrate local workflows only; they do not certify production infrastructure.

<p align="center">
  <img src="docs/screenshots/command-center.png" alt="Authenticated SUPPLYGUARD operations Command Center in light theme with synthetic supplier metrics" width="48%">
  <img src="docs/screenshots/command-center-dark.png" alt="The same authenticated operations Command Center in dark theme" width="48%">
</p>
<p align="center"><sub>Command Center, light and dark themes.</sub></p>

<p align="center">
  <img src="docs/screenshots/supplier-directory.png" alt="Supplier directory showing one synthetic active supplier with its contact address redacted" width="48%">
  <img src="docs/screenshots/supplier-onboarding.png" alt="Supplier onboarding wizard at the review step with synthetic draft information" width="48%">
</p>
<p align="center"><sub>Supplier directory and the onboarding review step.</sub></p>

<p align="center">
  <img src="docs/screenshots/compliance-document-review.png" alt="Reviewer workspace showing a synthetic certificate approved after a clean malware scan, with its rendered PDF preview" width="48%">
  <img src="docs/screenshots/approval-workflow.png" alt="Approved supplier approval journey and eligible procurement status with synthetic reviewer identifiers redacted" width="48%">
</p>
<p align="center"><sub>Clean document review and completed approval-to-eligibility workflow.</sub></p>

<p align="center">
  <img src="docs/screenshots/risk-assessment.png" alt="Explainable supplier risk assessment with synthetic data and illustrative policy weights" width="48%">
  <img src="docs/screenshots/mobile-interface.png" alt="Responsive authenticated Command Center at a 390 pixel mobile viewport" width="48%">
</p>
<p align="center"><sub>Explainable risk factors and the mobile interface. The mobile layout was checked at 390px and 360px with no horizontal overflow.</sub></p>

The supplier, requirement, certificate, approval, and assessment shown are synthetic. Theme and responsive screenshots were captured from the actual UI; internal QA actor identifiers are omitted or redacted.

## Release status and limitations

Each published change is checked by the public GitHub Actions workflow. Review the [Actions history](https://github.com/Mohammedkhalandar/supplyguard-portfolio/actions) for the exact revision you inspect.

This project is **not production-approved**. Local Garage testing does not verify a deployed cloud S3 provider. External email delivery, authenticated manual NVDA speech acceptance, production-like load/SLOs, and release-owner production sign-off remain open. Do not treat CI success or portfolio walkthrough instructions as production certification.

See [Architecture](docs/ARCHITECTURE.md), [Design](docs/DESIGN.md), [Feature status](docs/FEATURES.md), [Release verification](docs/RELEASE.md), and the [Milestone plan](docs/PLAN.md).
