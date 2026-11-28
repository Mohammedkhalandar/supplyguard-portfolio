package com.supplyguard.operations;

import java.util.List;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class NotificationEmailWorker {
    private final JdbcClient db;
    private final TransactionTemplate transaction;
    private final EmailDeliveryProvider provider;
    private final EmailTemplateRenderer templates;
    private final EmailAddressHasher hasher;
    private final boolean enabled;

    NotificationEmailWorker(JdbcClient db,PlatformTransactionManager manager,ObjectProvider<EmailDeliveryProvider> providers,
                            EmailTemplateRenderer templates,EmailAddressHasher hasher,@Value("${supplyguard.email.enabled:false}") boolean enabled) {
        this.db=db;this.transaction=new TransactionTemplate(manager);this.templates=templates;this.hasher=hasher;this.enabled=enabled;
        this.provider=enabled?providers.getIfAvailable():null;
        if(enabled&&provider==null) throw new IllegalStateException("Email delivery is enabled but no provider adapter is configured.");
    }

    @Scheduled(fixedDelayString="${supplyguard.email.worker-ms:5000}",initialDelayString="${supplyguard.email.worker-ms:5000}")
    public void process() {
        if(!enabled)return;
        transaction.executeWithoutResult(status->db.sql("""
            UPDATE notification_email_outbox SET status='DEAD',claimed_at=NULL,failure_code='MAX_ATTEMPTS_EXHAUSTED'
            WHERE status='PROCESSING' AND attempts>=5 AND claimed_at<statement_timestamp()-interval '2 minutes'
            """).update());
        List<OutboxEmail> batch=transaction.execute(status->db.sql("""
            WITH due AS (
              SELECT e.id,e.organization_id,e.recipient_id,e.notification_job_id FROM notification_email_outbox e
              JOIN notification_email_preferences p ON p.organization_id=e.organization_id AND p.user_id=e.recipient_id
              WHERE p.email_enabled AND p.verified_at IS NOT NULL AND p.email_address IS NOT NULL
                AND ((e.status='PENDING' AND e.available_at<=statement_timestamp()) OR
                     (e.status='PROCESSING' AND e.attempts<5 AND e.claimed_at<statement_timestamp()-interval '2 minutes'))
              ORDER BY e.available_at,e.created_at,e.id LIMIT 20 FOR UPDATE OF e SKIP LOCKED
            )
            UPDATE notification_email_outbox e SET status='PROCESSING',attempts=e.attempts+1,claimed_at=statement_timestamp(),failure_code=NULL
            FROM due d
            JOIN notification_email_preferences p ON p.organization_id=d.organization_id AND p.user_id=d.recipient_id
            JOIN notification_jobs j ON j.organization_id=d.organization_id AND j.id=d.notification_job_id
            WHERE e.id=d.id
            RETURNING e.id,e.idempotency_key,e.attempts,j.kind
            """).query((r,n)->new OutboxEmail(r.getObject("id",UUID.class),r.getString("idempotency_key"),r.getInt("attempts"),
                r.getString("kind"))).list());
        if(batch==null)return;
        for(OutboxEmail email:batch) deliver(email);
    }

    private void deliver(OutboxEmail email) {
        try {
            transaction.executeWithoutResult(status -> sendAndRecord(email));
        } catch(EmailProviderException error) {
            fail(email,error.retryable(),error.failureCode());
        } catch(RuntimeException error) {
            LoggerFactory.getLogger(getClass()).warn("Email delivery failed for outbox item {} ({})",email.id(),error.getClass().getSimpleName());
            fail(email,true,"UNEXPECTED_PROVIDER_ERROR");
        }
    }

    private void sendAndRecord(OutboxEmail email) {
        Recipient initial=db.sql("""
            SELECT p.email_hash,p.email_address,p.locale FROM notification_email_preferences p
            JOIN notification_email_outbox e ON e.organization_id=p.organization_id AND e.recipient_id=p.user_id WHERE e.id=:id
            """).param("id",email.id()).query((r,n)->new Recipient(r.getString("email_address"),r.getString("locale"),r.getString("email_hash"))).optional().orElse(null);
        if(initial==null || initial.address()==null) {
            cancel(email.id());
            return;
        }
        String hash=initial.hash()==null?hasher.hash(initial.address()):initial.hash();
        if(initial.hash()==null) db.sql("INSERT INTO notification_email_address_controls(email_hash) VALUES(:hash) ON CONFLICT DO NOTHING")
            .param("hash",hash).update();
        boolean suppressed=db.sql("SELECT suppressed FROM notification_email_address_controls WHERE email_hash=:hash FOR UPDATE")
            .param("hash",hash).query(Boolean.class).optional().orElse(true);
        if(suppressed) {
            cancel(email.id());
            return;
        }
        // Keep the preference lock through the bounded provider request to linearize opt-out.
        var recipient=db.sql("""
            SELECT p.email_address,p.locale,p.email_hash FROM notification_email_preferences p
            WHERE p.organization_id=(SELECT organization_id FROM notification_email_outbox WHERE id=:id)
              AND p.user_id=(SELECT recipient_id FROM notification_email_outbox WHERE id=:id)
              AND p.email_enabled AND p.verified_at IS NOT NULL AND p.email_address IS NOT NULL
              AND (p.email_hash=:hash OR p.email_hash IS NULL)
            FOR UPDATE OF p
            """).param("id",email.id()).param("hash",hash).query((r,n)->new Recipient(r.getString("email_address"),r.getString("locale"),r.getString("email_hash"))).optional();
        if(recipient.isEmpty()) {
            cancel(email.id());
            return;
        }
        String status=db.sql("SELECT status FROM notification_email_outbox WHERE id=:id FOR UPDATE")
            .param("id",email.id()).query(String.class).optional().orElse("");
        if(!"PROCESSING".equals(status))return;
        Recipient target=recipient.get();
        if(target.hash()==null) {
            String actualHash=hasher.hash(target.address());
            if(!actualHash.equals(hash)) { cancel(email.id()); return; }
            db.sql("UPDATE notification_email_preferences SET email_hash=:hash WHERE organization_id=(SELECT organization_id FROM notification_email_outbox WHERE id=:id) AND user_id=(SELECT recipient_id FROM notification_email_outbox WHERE id=:id) AND email_hash IS NULL")
                .param("hash",hash).param("id",email.id()).update();
        }
        db.sql("UPDATE notification_email_outbox SET recipient_email_hash=:hash WHERE id=:id AND status='PROCESSING'")
            .param("hash",hash).param("id",email.id()).update();
        String providerId=provider.send(templates.render(email.kind(),target.address(),target.locale()),email.idempotencyKey());
        db.sql("UPDATE notification_email_outbox SET status='SENT',sent_at=statement_timestamp(),claimed_at=NULL,provider_message_id=:provider,failure_code=NULL WHERE id=:id AND status='PROCESSING'")
            .param("provider",providerId).param("id",email.id()).update();
        db.sql("INSERT INTO notification_email_attempts(outbox_id,attempt,outcome,provider_message_id) VALUES(:id,:attempt,'SENT',:provider)")
            .param("id",email.id()).param("attempt",email.attempt()).param("provider",providerId).update();
    }

    private void cancel(UUID id) {
        db.sql("UPDATE notification_email_outbox SET status='CANCELLED',claimed_at=NULL,failure_code='RECIPIENT_SUPPRESSED' WHERE id=:id AND status='PROCESSING'")
            .param("id",id).update();
    }

    private void fail(OutboxEmail email,boolean retryable,String failureCode) {
        transaction.executeWithoutResult(status->{
            String next=retryable&&email.attempt()<5?"PENDING":"DEAD";
            long delay=Math.min(3600,30L*(1L<<Math.min(4,email.attempt()-1)));
            db.sql("""
                UPDATE notification_email_outbox SET status=:status,claimed_at=NULL,failure_code=:code,
                    available_at=statement_timestamp()+:delay*interval '1 second'
                WHERE id=:id AND status='PROCESSING'
                """).param("status",next).param("code",failureCode).param("delay",delay).param("id",email.id()).update();
            db.sql("INSERT INTO notification_email_attempts(outbox_id,attempt,outcome,failure_code) VALUES(:id,:attempt,'FAILED',:code)")
                .param("id",email.id()).param("attempt",email.attempt()).param("code",failureCode).update();
        });
    }

    private record OutboxEmail(UUID id,String idempotencyKey,int attempt,String kind) {}
    private record Recipient(String address,String locale,String hash) {}
}
