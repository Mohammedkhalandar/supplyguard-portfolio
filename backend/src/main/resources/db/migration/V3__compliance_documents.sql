CREATE TABLE document_definitions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL REFERENCES organizations(id),
    code varchar(40) NOT NULL CHECK (code ~ '^[A-Z][A-Z0-9_]{1,39}$'),
    UNIQUE (organization_id, code),
    UNIQUE (organization_id, id)
);

CREATE TABLE compliance_requirements (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    definition_id uuid NOT NULL,
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    description varchar(1000) NOT NULL,
    country varchar(2) CHECK (country ~ '^[A-Z]{2}$'),
    mandatory boolean NOT NULL,
    enabled boolean NOT NULL,
    validity_days integer CHECK (validity_days BETWEEN 1 AND 3650),
    reviewer_id uuid NOT NULL REFERENCES app_users(id),
    version integer NOT NULL DEFAULT 0 CHECK (version >= 0),
    UNIQUE (organization_id, definition_id),
    UNIQUE (organization_id, id),
    FOREIGN KEY (organization_id, definition_id) REFERENCES document_definitions(organization_id, id)
);

CREATE TABLE compliance_documents (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    requirement_id uuid NOT NULL,
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (organization_id, supplier_id, requirement_id),
    UNIQUE (organization_id, id),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers(organization_id, id),
    FOREIGN KEY (organization_id, requirement_id) REFERENCES compliance_requirements(organization_id, id)
);

CREATE TABLE document_versions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    document_id uuid NOT NULL,
    number integer NOT NULL CHECK (number > 0),
    state varchar(24) NOT NULL CHECK (state IN ('DRAFT','UPLOADED','VALIDATING','PENDING_REVIEW',
        'APPROVED','REJECTED','CHANGES_REQUESTED','REVOKED','UPLOAD_EXPIRED')),
    scan_status varchar(24) NOT NULL DEFAULT 'WAITING' CHECK (scan_status IN
        ('WAITING','CLEAN','DEVELOPMENT_ONLY','FAILED','BLOCKED')),
    content_type varchar(40) CHECK (content_type IN ('application/pdf','image/png','image/jpeg')),
    filename varchar(180) NOT NULL,
    size_bytes integer NOT NULL CHECK (size_bytes BETWEEN 1 AND 10485760),
    sha256 char(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    reviewer_id uuid NOT NULL REFERENCES app_users(id),
    created_by uuid NOT NULL REFERENCES app_users(id),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    validity_days integer CHECK (validity_days BETWEEN 1 AND 3650),
    expires_at timestamptz,
    UNIQUE (document_id, number),
    UNIQUE (organization_id, id),
    FOREIGN KEY (organization_id, document_id) REFERENCES compliance_documents(organization_id, id)
);
CREATE INDEX document_versions_reviewer_idx ON document_versions(organization_id, reviewer_id, state);
CREATE INDEX document_versions_expiration_idx ON document_versions(organization_id, expires_at) WHERE state = 'APPROVED';
CREATE INDEX compliance_documents_supplier_idx ON compliance_documents(organization_id, supplier_id);

CREATE TABLE document_upload_sessions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    version_id uuid NOT NULL UNIQUE,
    created_by uuid NOT NULL REFERENCES app_users(id),
    expires_at timestamptz NOT NULL,
    status varchar(12) NOT NULL CHECK (status IN ('OPEN','FINALIZED','EXPIRED')),
    FOREIGN KEY (organization_id, version_id) REFERENCES document_versions(organization_id, id)
);
CREATE INDEX document_upload_cleanup_idx ON document_upload_sessions(expires_at) WHERE status = 'OPEN';

CREATE TABLE document_reviews (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    version_id uuid NOT NULL,
    reviewer_id uuid NOT NULL REFERENCES app_users(id),
    decision varchar(24) NOT NULL CHECK (decision IN ('APPROVED','REJECTED','CHANGES_REQUESTED','REVOKED')),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE (version_id, decision),
    UNIQUE (organization_id, id),
    FOREIGN KEY (organization_id, version_id) REFERENCES document_versions(organization_id, id)
);

CREATE TABLE document_review_comments (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    review_id uuid NOT NULL,
    body varchar(2000) NOT NULL CHECK (btrim(body) <> ''),
    FOREIGN KEY (organization_id, review_id) REFERENCES document_reviews(organization_id, id)
);

CREATE TABLE document_audit_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL REFERENCES organizations(id),
    requirement_id uuid,
    version_id uuid,
    actor_id uuid REFERENCES app_users(id),
    action varchar(40) NOT NULL,
    before_state varchar(24),
    after_state varchar(24),
    reason varchar(2000),
    occurred_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    FOREIGN KEY (organization_id, requirement_id) REFERENCES compliance_requirements(organization_id, id),
    FOREIGN KEY (organization_id, version_id) REFERENCES document_versions(organization_id, id),
    CHECK ((requirement_id IS NULL) <> (version_id IS NULL))
);
CREATE INDEX document_audit_version_idx ON document_audit_events(organization_id, version_id, occurred_at);
