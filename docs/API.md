# API

| Request | Access | Result |
| --- | --- | --- |
| GET /actuator/health | Public | Aggregate status, with HTTP 503 when down |
| GET /api/session | Bearer token | OIDC subject for a valid Supplyguard API token, or HTTP 401 |

Supplier operations use the following authenticated routes. `{organization}` and `{supplier}` are UUIDs.

| Request | Result |
| --- | --- |
| GET /api/workspaces | The signed-in user's workspace memberships |
| GET /api/organizations/{organization}/suppliers | Page with `items`, `page`, `size`, and `total` |
| POST /api/organizations/{organization}/suppliers | HTTP 201 with the created supplier and its Location |
| GET /api/organizations/{organization}/suppliers/{supplier} | Supplier profile and current version |
| PUT /api/organizations/{organization}/suppliers/{supplier} | Updated profile, with optimistic version checking |
| GET /api/organizations/{organization}/suppliers/{supplier}/invitations | Up to 50 recent invitations, newest first |
| POST /api/organizations/{organization}/suppliers/{supplier}/invitations | HTTP 201 with invitation metadata and a one-time local email preview |
| POST /api/invitations/accept | HTTP 204 after acceptance by the verified recipient |

The directory accepts `page` (zero-based), `size` (1 to 100), `search` (case-insensitive literal name or email), `status` (ACTIVE or INACTIVE), and `sort` (NAME or UPDATED). Creation accepts `name`, `contactEmail`, and a two-letter uppercase `country` code. Updates also require `status` and the last-seen `version`. Acceptance takes a JSON object with a `token` field.

Domain errors use Problem Details with a stable `code` and optional validation `fields`. Duplicate names and stale versions return 409. Unauthenticated requests return 401, insufficient workspace roles return 403, and inaccessible workspace or supplier IDs return 404.

The document API is versioned at `/api/v1/documents`. Its [OpenAPI contract](../backend/src/main/resources/static/openapi/documents.yaml) is served at `/openapi/documents.yaml`. It covers workspace, supplier, reviewer and requirement reads, requirement writes, evidence coverage, upload initiation and transfer, finalization and cancellation, inventory and expiration filters, metadata, version history, protected content and review decisions.

The approval API is versioned at `/api/v1/approvals`. Its [OpenAPI contract](../backend/src/main/resources/static/openapi/approvals.yaml) is served at `/openapi/approvals.yaml`. It covers policy publication, reviewer assignments, the paginated queue, submission, decisions, history, suspension, reinstatement, eligibility, and advisory risk. Commands with stale request revisions or policy versions return 409.

The operations API uses `/api/v1/operations` with Keycloak bearer authentication. `GET /workspaces` returns memberships. `GET /{org}/dashboard?days=30` returns overview counts and chart data. `GET /{org}/records?filter=EXPIRING` returns drill-downs, and `GET /{org}/activity` returns audit rows. Both accept bounded `page` and `size` parameters. `GET /{org}/notifications` returns the caller's inbox and unread count. `PUT /{org}/notifications/{id}/read` acknowledges one item idempotently. Admins can use `GET /{org}/notification-jobs` and `GET /{org}/notification-jobs/{id}/attempts` to inspect delivery and retry history.
