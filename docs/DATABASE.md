# Database

Flyway V1 creates organizations, application users, and memberships. Application users have a unique issuer and subject pair. Memberships use a composite organization and user key, a constrained role, and a user lookup index. UUID keys and foreign keys define ownership. No seed records are included.

Flyway V2 adds workspace-owned suppliers, their invitations, supplier contacts, and supplier audit events. Composite foreign keys prevent invitations, contacts, and audit events from referencing suppliers in another workspace. Supplier names are unique case-insensitively within a workspace. Supplier updates increment a version checked by the SQL update. Invitation records contain a SHA-256 token digest and acceptance metadata.

Flyway V3 adds document definitions and compliance requirements, supplier evidence, document versions, upload sessions, reviews, review comments, and document-specific audit events. Composite foreign keys keep evidence and audit history inside their organization. Requirements are versioned for optimistic edits. Document locks serialize current-version creation and decisions. Document bytes live outside PostgreSQL under server-generated version UUIDs.

Expiration is derived from the current approved version's stored expiry. Revocation records a new decision and timeline entry. Revisions keep earlier evidence and decisions and start a new validation cycle. V1 and V2 are unchanged.

Flyway V4 adds approval policies and versions, risk rules, supplier approval requests and stages, reviewer decisions, suspensions, risk snapshots, and approval audit events. Composite foreign keys retain workspace boundaries. Append-only triggers protect decisions, rules, published policies, assessments, and audit events. Eligibility is derived directly from PostgreSQL and requires no history table.

Flyway V5 adds the durable notification outbox, delivery attempts, and per-recipient inbox. Unique event keys deduplicate reminders and events. Transactional triggers capture approval, supplier, and document events. No earlier migration was edited.

Flyway V6 adds email notification preferences, outbox attempts and stable provider idempotency. V7 adds English/Spanish preference locale, keyed recipient suppression hashes, provider message correlation, and a minimal webhook event ledger. Existing V6 preference rows remain valid and receive a lazy suppression-hash backfill when safely processed; V1–V6 migrations are forward-only and were not modified. A clean isolated PostgreSQL run applied V1–V7 and passed Flyway validation in the 2026-11-28 release test.
