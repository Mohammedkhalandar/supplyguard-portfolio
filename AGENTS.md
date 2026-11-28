# Supplyguard contributor instructions

- Work within the active milestone in docs/PLAN.md. Preserve existing work and keep the documentation current.
- Keep the React app in frontend and the Java 21 modular monolith in backend. Add domain code under com.supplyguard by business capability. Keep controllers focused on HTTP and place business rules in domain or application code.
- Use PostgreSQL and forward-only Flyway migrations. Never edit a migration already applied in a shared environment. Keep tenant relationships explicit and derive membership server-side.
- Use OIDC identities and enforce tenant membership and resource permissions on the server before accessing tenant data. Never commit credentials or document contents. Treat approval and procurement eligibility as separate decisions.
- Use the existing design tokens and semantic controls. Verify keyboard access, visible focus, mobile layout, and reduced-motion behavior. Label unavailable states and any demo fixtures explicitly.
- Run npm ci, npm test, and npm run build in frontend. Run mvn -f backend/pom.xml verify and docker compose config from the root. Exercise the running stack and capture blockers accurately before marking a milestone verified.
