# Authentication

Local Compose imports the supplyguard Keycloak realm with a public Authorization Code client using PKCE S256. It restricts localhost redirects to the dashboard, supplier routes, invitation route, and silent session callback. It adds supplyguard-api to access-token audiences. The realm contains no fixture users.

The API verifies issuer, audience, signature, and expiry. React uses the Keycloak adapter and keeps access and refresh tokens in memory. PostgreSQL resolves workspace membership from the verified issuer and subject. Admin and procurement roles manage suppliers, reviewers read the directory, and supplier contacts cannot browse it. Changing the organization in a URL grants no access.

The API CORS policy allows GET, POST, PUT, and DELETE requests with Authorization or Content-Type from SUPPLYGUARD_FRONTEND_ORIGIN, which defaults to http://localhost:5173. Browser credential sharing is disabled. The Vite development proxy forwards application API requests on the same origin.

An invitation requires the issued token and a Keycloak account with the invited email address and a verified email claim. Acceptance consumes the token and records the supplier contact in one database transaction.

Approval endpoints resolve workspace roles from the verified issuer and subject. Administrators publish policy, assign reviewers, suspend, and reinstate. Review decisions require an active reviewer role and assignment to the current stage. Linked supplier contacts can submit and see their own approval history. Workspace employees can read eligibility and advisory risk. Administrators and procurement users can record risk snapshots. The local Keycloak client permits the approval workspace routes.
