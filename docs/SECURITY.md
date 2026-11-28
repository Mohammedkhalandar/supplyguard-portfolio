# Security

Public health responses omit component details. The API is stateless and uses bearer authentication. Only health and the authenticated session route are exposed by the security policy. Local infrastructure settings are for development.

Tenant endpoints require verified membership, resource-level authorization, scoped queries, and tests against cross-tenant access. Keep tokens and secrets out of source control and logs. Future supplier decisions and eligibility changes require auditable provenance.
