package com.supplyguard.operations;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class NotificationEmailRetention {
    private final JdbcClient db;
    private final int retentionDays;
    NotificationEmailRetention(JdbcClient db,@Value("${supplyguard.email.retention-days:365}") int retentionDays) {
        if(retentionDays<30 || retentionDays>3650) throw new IllegalArgumentException("Email retention must be between 30 and 3650 days.");
        this.db=db;this.retentionDays=retentionDays;
    }

    @Scheduled(cron="${supplyguard.email.retention-cron:0 25 3 * * *}",zone="UTC")
    @Transactional
    public int purgeExpired() {
        db.sql("DELETE FROM notification_email_webhook_events WHERE received_at < statement_timestamp() - (:days * interval '1 day')")
            .param("days",retentionDays).update();
        int removed=db.sql("DELETE FROM notification_email_outbox WHERE status IN ('SENT','DEAD','CANCELLED') AND created_at < statement_timestamp() - (:days * interval '1 day')")
            .param("days",retentionDays).update();
        db.sql("DELETE FROM notification_email_address_controls c WHERE NOT c.suppressed AND NOT EXISTS (SELECT 1 FROM notification_email_preferences p WHERE p.email_hash=c.email_hash) AND NOT EXISTS (SELECT 1 FROM notification_email_outbox e WHERE e.recipient_email_hash=c.email_hash)")
            .update();
        return removed;
    }
}
