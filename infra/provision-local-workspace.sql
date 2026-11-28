\set ON_ERROR_STOP on
BEGIN;
INSERT INTO organizations (id, name) VALUES (:'organization_id'::uuid, :'organization_name')
ON CONFLICT (id) DO NOTHING;
INSERT INTO app_users (oidc_issuer, oidc_subject) VALUES (:'issuer', :'subject')
ON CONFLICT (oidc_issuer, oidc_subject) DO NOTHING;
INSERT INTO memberships (organization_id, user_id, role)
SELECT :'organization_id'::uuid, id, :'role' FROM app_users
WHERE oidc_issuer = :'issuer' AND oidc_subject = :'subject'
ON CONFLICT (organization_id, user_id) DO NOTHING;
COMMIT;
