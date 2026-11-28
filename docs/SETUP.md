# Local setup

Use the commands in the root README. The default endpoints are frontend port 5173, API port 8080, PostgreSQL port 5432, and Keycloak port 8081. Compose binds the infrastructure ports to loopback.

Copy `.env.example` to `.env` and set unique local-only values for the required `POSTGRES_PASSWORD` and `KEYCLOAK_ADMIN_PASSWORD` before starting Compose. Compose fails closed when either value is missing. Keep `.env` untracked and never reuse a staging or production credential. The API reads `SUPPLYGUARD_DB_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD`, `SUPPLYGUARD_ISSUER`, and `SUPPLYGUARD_FRONTEND_ORIGIN`; Compose does not automatically export its `.env` values to a separately launched Java process. Use an isolated database for development.

## Compose verification on Windows

Install and start Docker Desktop if authorized, then open a new PowerShell session. If a local PostgreSQL service already uses port 5432, select a free port for Compose, such as 55433.

```powershell
docker version
docker compose version
if (!(Test-Path .env)) { Copy-Item .env.example .env }
# Edit .env and set unique local POSTGRES_PASSWORD and KEYCLOAK_ADMIN_PASSWORD values.
$env:SUPPLYGUARD_POSTGRES_PORT = '55433'
$env:SUPPLYGUARD_DB_URL = 'jdbc:postgresql://localhost:55433/supplyguard'
Get-Content .env | Where-Object { $_ -match '^\s*([^#][^=]*)=(.*)$' } | ForEach-Object { [Environment]::SetEnvironmentVariable($Matches[1].Trim(), $Matches[2].Trim(), 'Process') }
docker compose config --quiet
docker compose up -d --wait postgres keycloak
docker compose ps
Invoke-RestMethod 'http://localhost:8081/realms/supplyguard/.well-known/openid-configuration' |
    Select-Object issuer
mvn.cmd -f backend/pom.xml spring-boot:run
```

If Keycloak discovery is still starting, wait for the realm import to finish in `docker compose logs keycloak` and retry the request. In a second terminal, check API health and record the applied Flyway version. Restart the services, then recreate the containers with the same environment and named volume to check that migration history persists.

```powershell
$env:SUPPLYGUARD_POSTGRES_PORT = '55433'
Invoke-RestMethod 'http://localhost:8080/actuator/health'
docker compose exec -T postgres psql -U supplyguard -d supplyguard -c 'TABLE flyway_schema_history;'
$probe = [guid](docker compose exec -T postgres psql -U supplyguard -d supplyguard -Atq -v ON_ERROR_STOP=1 -c "INSERT INTO organizations(name) VALUES ('Compose persistence smoke test') RETURNING id;")
docker compose restart postgres keycloak
docker compose up -d --force-recreate --wait postgres keycloak
docker compose exec -T postgres psql -U supplyguard -d supplyguard -c 'TABLE flyway_schema_history;'
$persisted = docker compose exec -T postgres psql -U supplyguard -d supplyguard -Atq -v ON_ERROR_STOP=1 -c "SELECT id FROM organizations WHERE id = '$probe';"
if ($persisted -ne $probe.ToString()) { throw 'PostgreSQL persistence check failed.' }
docker compose exec -T postgres psql -U supplyguard -d supplyguard -v ON_ERROR_STOP=1 -c "DELETE FROM organizations WHERE id = '$probe';"
Invoke-RestMethod 'http://localhost:8080/actuator/health'
```

A PostgreSQL instance can substitute for the Compose database. Create a dedicated empty database owned by a dedicated development role and provide its JDBC URL and credentials. Flyway migrates it when the backend starts.

For a hosted frontend, route /api and /actuator/health to the API on the same origin, and serve other frontend routes from index.html. Vite handles this proxy in development. Set VITE_KEYCLOAK_URL before building if Keycloak uses another origin and update the client redirect and web-origin settings for that deployment.

## Provision a local procurement user

Create a user with a permanent password in the `supplyguard` realm in Keycloak. Copy the UUID from the user's details. After Flyway migrates the local database, run this command with that subject and the intended workspace ID. For an existing workspace, reuse its ID. This script inserts a membership only when one is absent.

```powershell
$subject = '<Keycloak user UUID>'
$organization = [guid]::NewGuid().ToString()
psql -h localhost -p 5432 -U supplyguard -d supplyguard `
  -v "organization_id=$organization" -v 'organization_name=Procurement' `
  -v 'issuer=http://localhost:8081/realms/supplyguard' -v "subject=$subject" `
  -v 'role=PROCUREMENT' -f infra/provision-local-workspace.sql
```

Adjust the port and database for the local instance in use. Open Suppliers in the dashboard and sign in. To test an invitation, create a separate Keycloak user with the supplier contact's email set to verified, generate the invitation on the supplier profile, and open the preview link in a separate browser session. The preview provides the real one-time URL and sends no email. Keycloak startup import skips existing realms. If reusing a realm imported before Milestone 2, update the client redirect and logout URIs to match `infra/supplyguard-realm.json`.

### Run Keycloak without Docker

With an extracted Keycloak 26.7.4 distribution and a local PostgreSQL database for Supplyguard, copy the realm file into the distribution's `data/import` directory. In PowerShell, set `KC_BOOTSTRAP_ADMIN_USERNAME` and `KC_BOOTSTRAP_ADMIN_PASSWORD` for a new local installation, then run `bin\kc.bat start-dev --http-host=127.0.0.1 --http-port=8081 --hostname=http://localhost:8081 --import-realm` from the Keycloak directory. The application can use its default issuer with this configuration.

### Run the document workspace

Provision one `ADMIN` and one `REVIEWER` in the same organization with the local SQL script. Provision a supplier contact through a supplier invitation. The administrator can then create a requirement in Documents and assign the reviewer. If Keycloak already imported the realm, add the two document routes from `infra/supplyguard-realm.json` to the client's allowed redirect URIs.

The default scanner mode keeps every finalized upload quarantined. To demonstrate the workflow with non-sensitive local fixtures, explicitly enable the `local-documents` profile and development validation:

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local-documents'
$env:SUPPLYGUARD_DOCUMENT_SCANNER = 'development'
mvn.cmd -f backend/pom.xml spring-boot:run
```

This development mode validates format and SHA-256 and labels the result `DEVELOPMENT_ONLY`. It performs no malware scan. For deployed environments use `SUPPLYGUARD_DOCUMENT_SCANNER=clamd` with a private ClamAV daemon, the configured host and port, and a stream limit of at least 10 MiB. Keep the development profile disabled. Missing or failed scanner responses keep evidence unavailable for review and download. The original uploader can retry validation from the document page.

The file adapter defaults to `.cache/document-objects`. Keep this path private and outside any static web root. For S3-compatible storage, pre-create a private bucket, set `SUPPLYGUARD_DOCUMENT_STORAGE=s3`, `SUPPLYGUARD_DOCUMENT_S3_BUCKET`, `SUPPLYGUARD_DOCUMENT_S3_REGION`, and optionally `SUPPLYGUARD_DOCUMENT_S3_ENDPOINT`. Supply AWS credentials through the SDK credential chain. The application uses server-side object access and proxies authorized downloads.
