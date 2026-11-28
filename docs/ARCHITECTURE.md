# Architecture

The approval module owns policy versions, assignments, decisions, suspensions, and recorded risk. The eligibility service reads approval and compliance in one PostgreSQL snapshot, sharing the document gate's coverage rules. See [Approval, eligibility, and risk](APPROVALS.md) for state and transaction boundaries.

Vite serves the React and TypeScript application and proxies the health request to Spring Boot in development. Spring Boot exposes a stateless bearer-token API and checks PostgreSQL through Actuator. Flyway owns the database schema. Keycloak supplies a local OIDC issuer.

The backend starts with one deployable modular monolith. Planned boundaries are identity, organizations and membership, suppliers and invitations, compliance policies, documents, approval, risk, eligibility, audit, and notifications. Domain packages will own their rules and persistence boundaries as they are implemented.
