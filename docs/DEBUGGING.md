# Debugging

For a stale approval conflict, reload the supplier journey and confirm its current policy version, stage and assignment before retrying. For unexpected ineligibility, inspect the reason codes and the newest evidence in the document center. Check the database timestamp and evidence expiry when investigating a time boundary. The explicit local development scanner mode is required to trust development-only fixtures.

If the dashboard reports the service as unavailable, check Vite output and request http://localhost:8080/actuator/health directly. If health reports DOWN, check API logs and PostgreSQL connectivity. For startup failures, inspect Flyway logs and confirm that the configured role owns the development schema.

If port 5432 is already occupied, inspect existing services before starting Compose. Use a separate host port and update SUPPLYGUARD_DB_URL when appropriate. If bearer validation fails, compare the token issuer and audience to the expected realm URL and supplyguard-api.
