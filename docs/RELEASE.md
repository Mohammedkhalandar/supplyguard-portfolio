# Release verification

Use an isolated environment, disposable databases and storage, and authorized test identities. Record artifact versions, migration checksums, and gate results before approving a release.

## Candidate gates

1. Run `npm ci`, `npm test`, `npm run build`, and `npm audit --audit-level=high` from `frontend`. Run `mvn -f backend/pom.xml verify` with a dedicated PostgreSQL test database. Confirm the expected integration tests ran and Flyway validated every applied migration.
2. Run `docker compose config --quiet` and `docker compose up -d --wait` in an isolated Compose project. The current Compose file provides PostgreSQL and Keycloak. Start the packaged API and built frontend separately. Verify database health, Keycloak discovery and sign-in, API health, and authenticated browser workflows. Restart one service at a time and confirm test records and Keycloak identities persist. Keep volumes intact.
3. Verify the GitHub Actions run on the exact candidate commit. Review dependency advisory results, tenant and permission checks, CORS, and authentication. Record skipped tests separately.
4. Use a disposable object key in an authorized private bucket. Verify signed write and read, exact content after service restart when applicable, and deletion. For live malware scanning, test a clean file and the official harmless EICAR fixture in an isolated scanner environment and verify the infected file stays unavailable. Use the authorized test mailbox for an actual delivery receipt.
5. Exercise keyboard and assistive-technology workflows in the built frontend. Record network and device settings for browser timings on the dashboard and document preview.

## Database recovery drill

1. Record the prior application artifact, configuration, and Flyway history. Quiesce writes for the rollback rehearsal or use a database dedicated to the drill.
2. Make a custom-format backup with `pg_dump -Fc -f <archive> <fixture-source>`. Use the configured PostgreSQL connection parameters and secure credential source. Keep the archive out of version control.
3. Create a separate empty target and run `pg_restore --exit-on-error --single-transaction -d <empty-fixture-target> <archive>`. Compare Flyway history and known fixture values with the pre-change snapshot.
4. Start the prior artifact with the restored target's connection configuration and verify health and critical reads. Keep the candidate database intact. A schema-changing release requires its own compatibility and recovery rehearsal, including how post-snapshot writes would be handled.

## Isolated Windows staging

## Production configuration guard

Run with the `production` profile only after setting database, OIDC, frontend, storage and scanner variables. Startup checks require PostgreSQL `sslmode=verify-full`, HTTPS OIDC/frontend URLs, S3 mode with a bucket, ClamAV, and HTTPS for a configured S3 endpoint. These checks run before Flyway migration. If email is enabled, provider key, sender, signed webhook secret and stable suppression key are mandatory. External email stays disabled by default. The repository includes a private-bucket CloudFormation template, but it was not deployed or validated against a provider account during this review; IAM and bucket policies still require deployment-owner review.

Do not enable delivery until a verified sender, authorized test recipient, bounce/complaint webhook, monitoring, support ownership, and retention/legal review are in place. Do not point local tests at a deployed S3 service.

Use the Linux Docker context. Pick an unused `sg-staging-<timestamp>` project name and verify that ports 55433, 18081, 18080, and 15173 are free. The staging overlay publishes PostgreSQL and Keycloak on loopback and gives each project separate storage. Start the API and built frontend on the host using the two remaining loopback ports.

1. Under `.cache`, generate a copy of `infra/supplyguard-realm.json` with every `http://localhost:5173` replaced by `http://localhost:15173`. In an ignored staging env file set `SUPPLYGUARD_STAGING_REALM_FILE` to that absolute path and choose distinct random values for `SUPPLYGUARD_STAGING_DB_PASSWORD` and `SUPPLYGUARD_STAGING_KEYCLOAK_PASSWORD`.
2. Use `docker --context desktop-linux compose --env-file <staging-env> -p <staging-project> -f compose.yaml -f infra/compose.staging.yaml config --quiet`. Use the same flags for `up -d --wait`, `ps`, `logs`, and controlled `restart postgres keycloak`. Use `stop` when pausing staging so the containers and volumes remain available.
3. Start the packaged API with `java -Duser.timezone=UTC -jar <artifact> --server.address=127.0.0.1 --server.port=18080`. UTC avoids sending the Windows JVM's legacy time-zone alias to the PostgreSQL container. Set `SUPPLYGUARD_DB_URL=jdbc:postgresql://127.0.0.1:55433/supplyguard_staging`, `POSTGRES_USER=supplyguard`, `POSTGRES_PASSWORD` to the staging database password, `SUPPLYGUARD_ISSUER=http://localhost:18081/realms/supplyguard`, `SUPPLYGUARD_FRONTEND_ORIGIN=http://localhost:15173`, and `SUPPLYGUARD_DOCUMENT_DIRECTORY` to a fresh staging-only path. The scanner can remain disabled for supplier and operations tests.
4. Set `VITE_KEYCLOAK_URL=http://localhost:18081` before compiling the frontend and set `SUPPLYGUARD_API_TARGET=http://127.0.0.1:18080` for the preview server. Run `npm run preview -- --host localhost --port 15173 --strictPort`. Check OIDC discovery, API health and the browser before using test accounts.
5. Verify Flyway V1–V6, role and tenant boundaries, live metrics and notifications. After controlled restarts, sign in again and verify supplier and notification records. Dump the staging database and restore into a separate disposable target. Keep credentials, container logs and backups under the ignored staging directory.

## 2026-11-28 release gate update

- Streaming sampler PR #1 passed local isolated 30-second acceptance: 31 snapshots / 93 rows, no missed/invalid rows, exit 0, cadence 984/998/1015 ms min/median/max. Idle-only peaks: PostgreSQL 5.71% / 99.45 MiB; Garage 3.70% / 8.57 MiB; ClamAV 2.60% / 966.7 MiB; DB connections max 1. Hosted PR check [46155782466](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/46155782466) passed; PR merged as `b12e344`.
- Local email implementation is configured off by default. Verified OIDC email claim plus explicit per-user preference is required before enqueue; outbox attempts use stable idempotency keys, bounded retries, and generic notification templates. Evidence is local HTTP mock + disposable PostgreSQL only; actual provider delivery is OPEN.
- Full Maven verify on a clean disposable QA database applied Flyway V1-V6 and passed 72 tests (65 passed, 7 optional S3 skipped). Standard target packaging collided with the running app's locked JAR; a temporary build-output descriptor completed full verify successfully. Frontend 14/14 tests and TypeScript/Vite production build passed.
- Source commit 752cf21a2a9513c99e121f232c0f104d6fe0ced7 passed hosted [Release checks run 46159618681](https://github.com/Mohammedkhalandar/supplyguard/actions/runs/46159618681): backend 72 tests (65 passed, 7 optional S3 skipped), Flyway V1-V6 validation/API smoke, frontend tests/build, npm audit, OSV scan, and Linux/Windows sampler checks.
- `npm ci` could not replace locked frontend dependencies; `npm audit --audit-level=high` found 0 vulnerabilities. NVDA spoken output remains BLOCKED. Deployed-provider S3, real email receipt, and production sign-off remain OPEN. Do not mark Milestone 6 complete.
- Final email review follow-up: opt-out/send concurrency is linearized by preference-then-outbox row locks through the bounded provider call; PostgreSQL regression passed. Fresh isolated DB + Garage S3 + ClamAV Maven verify passed 73/73 with 0 skipped, Flyway V1-V6; frontend clean-copy `npm ci`, 14/14 tests, production build, and npm audit (0 findings) passed. No email configuration or mailbox is present, so no external delivery was attempted. Deployed-provider S3, NVDA speech, and production approval remain open.

## CI current-schema database recovery rehearsal

The backend Release checks contain an **isolated, disposable** PostgreSQL custom-format `pg_dump` / `pg_restore` check after the API has applied Flyway V1–V7. The check inserts a synthetic organization, creates a separate empty recovery database, restores into it with `--exit-on-error --single-transaction`, then compares migration versions/checksums and confirms the fixture exists on both sides. It runs inside the workflow-specific Compose project and removes the runner-local archive; the job's existing cleanup destroys only that isolated CI environment.

This is an **automated current-schema data-restore rehearsal**, not a production disaster-recovery sign-off, time-to-recovery benchmark, application downgrade test, cross-region restore, or validation of external object storage. Release-owner review of deployment-specific backup/rollback remains open.
