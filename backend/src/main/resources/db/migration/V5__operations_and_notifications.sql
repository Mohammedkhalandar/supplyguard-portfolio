CREATE TABLE notification_jobs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL REFERENCES organizations(id),
    supplier_id uuid NOT NULL,
    recipient_id uuid NOT NULL REFERENCES app_users(id),
    event_key text NOT NULL,
    kind text NOT NULL,
    status text NOT NULL DEFAULT 'PENDING' CHECK(status IN ('PENDING','DELIVERED','DEAD','CANCELLED')),
    attempts integer NOT NULL DEFAULT 0 CHECK(attempts BETWEEN 0 AND 5),
    available_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    UNIQUE(organization_id,recipient_id,event_key),
    UNIQUE(organization_id,recipient_id,id),
    FOREIGN KEY(organization_id,supplier_id) REFERENCES suppliers(organization_id,id)
);
CREATE INDEX notification_pending ON notification_jobs(available_at,id) WHERE status='PENDING';
CREATE INDEX notification_recipient ON notification_jobs(organization_id,recipient_id,created_at DESC,id);

CREATE TABLE notification_attempts (
    job_id uuid NOT NULL REFERENCES notification_jobs(id),
    attempt integer NOT NULL CHECK(attempt BETWEEN 1 AND 5),
    outcome text NOT NULL CHECK(outcome IN ('DELIVERED','FAILED','CANCELLED')),
    attempted_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY(job_id,attempt)
);

CREATE TABLE notification_inbox (
    job_id uuid PRIMARY KEY,
    organization_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    delivered_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    read_at timestamptz,
    FOREIGN KEY(organization_id,recipient_id,job_id) REFERENCES notification_jobs(organization_id,recipient_id,id)
);
CREATE INDEX inbox_recipient ON notification_inbox(organization_id,recipient_id,delivered_at DESC,job_id);

CREATE FUNCTION queue_supplier_notice(workspace uuid, supplier uuid, key text, notice text, audience text, assigned uuid DEFAULT NULL)
RETURNS void LANGUAGE sql AS $$
    INSERT INTO notification_jobs(organization_id,supplier_id,recipient_id,event_key,kind)
    SELECT workspace,supplier,m.user_id,key,notice FROM memberships m WHERE m.organization_id=workspace AND (
        (audience='EMPLOYEE' AND m.role IN ('ADMIN','PROCUREMENT')) OR
        (audience='CONTACT' AND m.role='SUPPLIER' AND EXISTS(SELECT 1 FROM supplier_contacts c
            WHERE c.organization_id=workspace AND c.supplier_id=supplier AND c.user_id=m.user_id)) OR
        (audience='ASSIGNED' AND m.role='REVIEWER' AND m.user_id=assigned))
    ON CONFLICT DO NOTHING;
$$;

CREATE FUNCTION enqueue_approval_notice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.action IN ('STEP_APPROVED','STEP_REJECTED','STEP_CHANGES_REQUESTED','SUPPLIER_SUSPENDED') THEN
        PERFORM queue_supplier_notice(NEW.organization_id,NEW.supplier_id,'approval:'||NEW.id,NEW.action,'EMPLOYEE');
        PERFORM queue_supplier_notice(NEW.organization_id,NEW.supplier_id,'approval:'||NEW.id,NEW.action,'CONTACT');
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER approval_notice AFTER INSERT ON supplier_approval_audit_events
FOR EACH ROW EXECUTE FUNCTION enqueue_approval_notice();

CREATE FUNCTION enqueue_assignment_notice() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE supplier uuid;
DECLARE revision integer;
BEGIN
    IF NEW.reviewer_id IS NOT NULL AND NEW.reviewer_id IS DISTINCT FROM OLD.reviewer_id THEN
        SELECT r.supplier_id,r.revision INTO supplier,revision FROM supplier_approval_requests r
        WHERE r.organization_id=NEW.organization_id AND r.id=NEW.request_id;
        PERFORM queue_supplier_notice(NEW.organization_id,supplier,'assignment:'||NEW.id||':'||revision,
            'REVIEWER_ASSIGNED','ASSIGNED',NEW.reviewer_id);
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER assignment_notice AFTER UPDATE OF reviewer_id ON supplier_approval_steps
FOR EACH ROW EXECUTE FUNCTION enqueue_assignment_notice();

CREATE FUNCTION enqueue_supplier_notice() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.event_type='INVITATION_CREATED' THEN
        PERFORM queue_supplier_notice(NEW.organization_id,NEW.supplier_id,'supplier:'||NEW.id,'INVITATION_CREATED','EMPLOYEE');
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER supplier_notice AFTER INSERT ON supplier_audit_events
FOR EACH ROW EXECUTE FUNCTION enqueue_supplier_notice();

CREATE FUNCTION enqueue_document_notice() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE supplier uuid;
BEGIN
    IF NEW.action='REVIEW_DECISION' AND NEW.after_state='CHANGES_REQUESTED' THEN
        SELECT d.supplier_id INTO supplier FROM document_versions v JOIN compliance_documents d
        ON d.id=v.document_id AND d.organization_id=v.organization_id
        WHERE v.organization_id=NEW.organization_id AND v.id=NEW.version_id;
        PERFORM queue_supplier_notice(NEW.organization_id,supplier,'document:'||NEW.id,'DOCUMENT_CORRECTIONS','CONTACT');
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER document_notice AFTER INSERT ON document_audit_events
FOR EACH ROW EXECUTE FUNCTION enqueue_document_notice();
