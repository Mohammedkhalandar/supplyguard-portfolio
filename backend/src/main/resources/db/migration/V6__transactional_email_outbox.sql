CREATE TABLE notification_email_preferences (
    organization_id uuid NOT NULL,
    user_id uuid NOT NULL,
    email_address varchar(254),
    verified_at timestamptz,
    email_enabled boolean NOT NULL DEFAULT false,
    updated_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (organization_id,user_id),
    FOREIGN KEY (organization_id,user_id) REFERENCES memberships(organization_id,user_id) ON DELETE CASCADE,
    CHECK (NOT email_enabled OR (email_address IS NOT NULL AND verified_at IS NOT NULL))
);

CREATE TABLE notification_email_outbox (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    organization_id uuid NOT NULL,
    notification_job_id uuid NOT NULL,
    recipient_id uuid NOT NULL,
    idempotency_key varchar(256) NOT NULL UNIQUE DEFAULT ('supplyguard-email/'||gen_random_uuid()::text),
    status text NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','PROCESSING','SENT','DEAD','CANCELLED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    available_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    claimed_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    sent_at timestamptz,
    provider_message_id varchar(255),
    failure_code varchar(64),
    UNIQUE (organization_id,notification_job_id,recipient_id),
    FOREIGN KEY (organization_id,recipient_id,notification_job_id)
      REFERENCES notification_jobs(organization_id,recipient_id,id) ON DELETE CASCADE
);
CREATE INDEX notification_email_pending ON notification_email_outbox(available_at,created_at,id)
    WHERE status IN ('PENDING','PROCESSING');

CREATE TABLE notification_email_attempts (
    outbox_id uuid NOT NULL REFERENCES notification_email_outbox(id) ON DELETE CASCADE,
    attempt integer NOT NULL CHECK (attempt BETWEEN 1 AND 5),
    outcome text NOT NULL CHECK (outcome IN ('SENT','FAILED')),
    failure_code varchar(64),
    provider_message_id varchar(255),
    attempted_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (outbox_id,attempt)
);