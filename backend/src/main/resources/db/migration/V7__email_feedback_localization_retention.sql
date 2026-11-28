ALTER TABLE notification_email_preferences
    ADD COLUMN locale varchar(2) NOT NULL DEFAULT 'en',
    ADD COLUMN email_hash varchar(64);

ALTER TABLE notification_email_preferences
    ADD CONSTRAINT notification_email_preferences_locale
        CHECK (locale IN ('en','es'));

CREATE TABLE notification_email_address_controls (
    email_hash varchar(64) PRIMARY KEY CHECK (email_hash ~ '^[0-9a-f]{64}$'),
    suppressed boolean NOT NULL DEFAULT false,
    suppression_reason text CHECK (suppression_reason IN ('PERMANENT_BOUNCE','COMPLAINT','PROVIDER_SUPPRESSED')),
    source_event_id varchar(255),
    created_at timestamptz NOT NULL DEFAULT statement_timestamp(),
    suppressed_at timestamptz,
    CHECK ((suppressed AND suppression_reason IS NOT NULL AND source_event_id IS NOT NULL AND suppressed_at IS NOT NULL)
        OR (NOT suppressed AND suppression_reason IS NULL AND source_event_id IS NULL AND suppressed_at IS NULL))
);

ALTER TABLE notification_email_outbox
    ADD COLUMN recipient_email_hash varchar(64),
    ADD CONSTRAINT notification_email_outbox_email_control
        FOREIGN KEY (recipient_email_hash) REFERENCES notification_email_address_controls(email_hash);

ALTER TABLE notification_email_preferences
    ADD CONSTRAINT notification_email_preferences_email_control
        FOREIGN KEY (email_hash) REFERENCES notification_email_address_controls(email_hash);

CREATE INDEX notification_email_preferences_hash ON notification_email_preferences(email_hash)
    WHERE email_hash IS NOT NULL;
CREATE INDEX notification_email_provider_message ON notification_email_outbox(provider_message_id)
    WHERE provider_message_id IS NOT NULL;
CREATE INDEX notification_email_provider_recipient ON notification_email_outbox(provider_message_id,recipient_email_hash)
    WHERE provider_message_id IS NOT NULL AND recipient_email_hash IS NOT NULL;

CREATE TABLE notification_email_webhook_events (
    message_id varchar(255) PRIMARY KEY,
    event_type varchar(64) NOT NULL,
    received_at timestamptz NOT NULL DEFAULT statement_timestamp()
);
