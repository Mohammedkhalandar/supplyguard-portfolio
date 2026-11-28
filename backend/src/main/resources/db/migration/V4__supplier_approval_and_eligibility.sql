CREATE TABLE approval_policies (
    organization_id uuid PRIMARY KEY REFERENCES organizations(id)
);
CREATE TABLE approval_policy_versions (
    organization_id uuid NOT NULL REFERENCES approval_policies(organization_id),
    version integer NOT NULL CHECK (version > 0),
    name varchar(120) NOT NULL CHECK (btrim(name) <> ''),
    step_count integer NOT NULL CHECK (step_count IN (1, 2)),
    separation_of_duties boolean NOT NULL,
    published_by uuid NOT NULL REFERENCES app_users(id),
    published_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (organization_id, version)
);
CREATE TABLE approval_risk_rules (
    organization_id uuid NOT NULL,
    policy_version integer NOT NULL,
    factor varchar(40) NOT NULL CHECK (factor IN ('MISSING_EVIDENCE','RECENT_EXPIRY','REPEATED_REJECTION','INACTIVE_ONBOARDING','OPEN_ISSUES')),
    weight integer NOT NULL CHECK (weight BETWEEN 0 AND 100),
    PRIMARY KEY (organization_id, policy_version, factor),
    FOREIGN KEY (organization_id, policy_version) REFERENCES approval_policy_versions(organization_id, version)
);

CREATE TABLE supplier_approval_requests (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    policy_version integer NOT NULL,
    submitted_by uuid NOT NULL REFERENCES app_users(id),
    status varchar(24) NOT NULL CHECK (status IN ('PENDING','APPROVED','REJECTED','CHANGES_REQUESTED')),
    revision integer NOT NULL DEFAULT 0 CHECK (revision >= 0),
    submitted_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    resolved_at timestamptz,
    UNIQUE (organization_id, id),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers(organization_id, id),
    FOREIGN KEY (organization_id, policy_version) REFERENCES approval_policy_versions(organization_id, version),
    CHECK ((status = 'PENDING') = (resolved_at IS NULL))
);
CREATE UNIQUE INDEX supplier_approval_open_once ON supplier_approval_requests(organization_id, supplier_id, policy_version)
    WHERE status = 'PENDING';
CREATE INDEX supplier_approval_recent ON supplier_approval_requests(organization_id, supplier_id, policy_version, submitted_at DESC, id);

CREATE TABLE supplier_approval_steps (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    request_id uuid NOT NULL,
    step_number integer NOT NULL CHECK (step_number IN (1, 2)),
    reviewer_id uuid REFERENCES app_users(id),
    UNIQUE (organization_id, id),
    UNIQUE (request_id, step_number),
    FOREIGN KEY (organization_id, request_id) REFERENCES supplier_approval_requests(organization_id, id)
);
CREATE INDEX supplier_approval_assignments ON supplier_approval_steps(organization_id, reviewer_id, request_id);
CREATE TABLE supplier_approval_decisions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    step_id uuid NOT NULL UNIQUE,
    actor_id uuid NOT NULL REFERENCES app_users(id),
    decision varchar(24) NOT NULL CHECK (decision IN ('APPROVED','REJECTED','CHANGES_REQUESTED')),
    reason varchar(2000) NOT NULL CHECK (btrim(reason) <> ''),
    decided_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    FOREIGN KEY (organization_id, step_id) REFERENCES supplier_approval_steps(organization_id, id)
);
CREATE TABLE supplier_suspensions (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    suspended_by uuid NOT NULL REFERENCES app_users(id),
    reason varchar(2000) NOT NULL CHECK (btrim(reason) <> ''),
    suspended_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    reinstated_by uuid REFERENCES app_users(id),
    reinstated_at timestamptz,
    reinstatement_reason varchar(2000),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers(organization_id, id),
    CHECK ((reinstated_at IS NULL AND reinstated_by IS NULL AND reinstatement_reason IS NULL)
        OR (reinstated_at IS NOT NULL AND reinstated_by IS NOT NULL AND btrim(reinstatement_reason) <> ''))
);
CREATE UNIQUE INDEX supplier_active_suspension ON supplier_suspensions(organization_id, supplier_id) WHERE reinstated_at IS NULL;

CREATE TABLE supplier_risk_assessments (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    supplier_id uuid NOT NULL,
    policy_version integer NOT NULL,
    recorded_by uuid NOT NULL REFERENCES app_users(id),
    assessed_at timestamptz NOT NULL DEFAULT transaction_timestamp(),
    score integer NOT NULL CHECK (score BETWEEN 0 AND 100),
    factors jsonb NOT NULL CHECK (jsonb_typeof(factors) = 'array'),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers(organization_id, id),
    FOREIGN KEY (organization_id, policy_version) REFERENCES approval_policy_versions(organization_id, version)
);
CREATE INDEX supplier_risk_history ON supplier_risk_assessments(organization_id, supplier_id, assessed_at DESC, id);
CREATE TABLE supplier_approval_audit_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL REFERENCES organizations(id),
    supplier_id uuid,
    request_id uuid,
    policy_version integer,
    actor_id uuid NOT NULL REFERENCES app_users(id),
    action varchar(40) NOT NULL,
    detail varchar(2000),
    occurred_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    FOREIGN KEY (organization_id, supplier_id) REFERENCES suppliers(organization_id, id),
    FOREIGN KEY (organization_id, request_id) REFERENCES supplier_approval_requests(organization_id, id),
    FOREIGN KEY (organization_id, policy_version) REFERENCES approval_policy_versions(organization_id, version)
);
CREATE INDEX supplier_approval_audit_history ON supplier_approval_audit_events(organization_id, supplier_id, occurred_at DESC);

CREATE FUNCTION reject_approval_history_mutation() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'Approval history is append-only' USING ERRCODE = '23514';
END;
$$;
CREATE TRIGGER immutable_policy_version BEFORE UPDATE OR DELETE ON approval_policy_versions
FOR EACH ROW EXECUTE FUNCTION reject_approval_history_mutation();
CREATE TRIGGER immutable_risk_rule BEFORE UPDATE OR DELETE ON approval_risk_rules
FOR EACH ROW EXECUTE FUNCTION reject_approval_history_mutation();
CREATE TRIGGER immutable_approval_decision BEFORE UPDATE OR DELETE ON supplier_approval_decisions
FOR EACH ROW EXECUTE FUNCTION reject_approval_history_mutation();
CREATE TRIGGER immutable_risk_assessment BEFORE UPDATE OR DELETE ON supplier_risk_assessments
FOR EACH ROW EXECUTE FUNCTION reject_approval_history_mutation();
CREATE TRIGGER immutable_approval_audit BEFORE UPDATE OR DELETE ON supplier_approval_audit_events
FOR EACH ROW EXECUTE FUNCTION reject_approval_history_mutation();
