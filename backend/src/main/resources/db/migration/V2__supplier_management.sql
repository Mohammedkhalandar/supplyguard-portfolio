CREATE TABLE suppliers (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL REFERENCES organizations(id),
    name varchar(160) NOT NULL CHECK (name = btrim(name) AND name <> ''),
    contact_email varchar(254) NOT NULL,
    country varchar(2) NOT NULL CHECK (country ~ '^[A-Z]{2}$'),
    status varchar(16) NOT NULL CHECK (status IN ('ACTIVE', 'INACTIVE')),
    version bigint NOT NULL DEFAULT 0 CHECK (version >= 0),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (organization_id, id)
);
CREATE UNIQUE INDEX suppliers_org_name_unique ON suppliers (organization_id, lower(name));
CREATE INDEX suppliers_org_status_updated_idx ON suppliers (organization_id, status, updated_at DESC, id);
CREATE INDEX suppliers_org_updated_idx ON suppliers (organization_id, updated_at DESC, id);

CREATE TABLE supplier_invitations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    email varchar(254) NOT NULL,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    created_by uuid NOT NULL REFERENCES app_users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    accepted_at timestamptz,
    accepted_by uuid REFERENCES app_users(id),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers (organization_id, id),
    CHECK (expires_at > created_at),
    CHECK ((accepted_at IS NULL AND accepted_by IS NULL) OR
           (accepted_at >= created_at AND accepted_at < expires_at AND accepted_by IS NOT NULL))
);
CREATE INDEX supplier_invitations_supplier_idx ON supplier_invitations (organization_id, supplier_id, created_at DESC);

CREATE TABLE supplier_contacts (
    organization_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    user_id uuid NOT NULL REFERENCES app_users(id),
    PRIMARY KEY (organization_id, supplier_id, user_id),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers (organization_id, id)
);

CREATE TABLE supplier_audit_events (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    organization_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    actor_id uuid NOT NULL REFERENCES app_users(id),
    event_type varchar(32) NOT NULL CHECK (event_type IN
        ('SUPPLIER_CREATED', 'SUPPLIER_UPDATED', 'INVITATION_CREATED', 'INVITATION_ACCEPTED')),
    occurred_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers (organization_id, id)
);
CREATE INDEX supplier_audit_supplier_idx ON supplier_audit_events (organization_id, supplier_id, occurred_at DESC);
