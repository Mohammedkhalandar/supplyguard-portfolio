package com.supplyguard.operations;

import com.supplyguard.documents.DocumentValidation;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class NotificationWorker {
    private final JdbcClient db;
    private final DocumentValidation validation;
    private final TransactionTemplate delivery;
    private final boolean emailEnabled;

    NotificationWorker(JdbcClient db,DocumentValidation validation,PlatformTransactionManager manager,
                                            @org.springframework.beans.factory.annotation.Value("${supplyguard.email.enabled:false}") boolean emailEnabled) {
        this.db=db;this.validation=validation;this.emailEnabled=emailEnabled;
        delivery=new TransactionTemplate(manager);
        delivery.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    @Transactional
    @Scheduled(fixedDelayString="${supplyguard.operations.monitor-ms:60000}",initialDelayString="${supplyguard.operations.monitor-ms:60000}")
    public void monitor() {
        db.sql("""
            WITH latest AS (
              SELECT DISTINCT ON (organization_id,document_id) organization_id,document_id,id,state,scan_status,expires_at
              FROM document_versions ORDER BY organization_id,document_id,number DESC
            ), candidates AS (
              SELECT v.organization_id,d.supplier_id,v.id,v.expires_at,
                CASE WHEN v.expires_at<=transaction_timestamp() THEN 'EVIDENCE_EXPIRED' ELSE 'EVIDENCE_EXPIRING' END AS kind
              FROM latest v JOIN compliance_documents d ON d.organization_id=v.organization_id AND d.id=v.document_id
              JOIN suppliers s ON s.organization_id=d.organization_id AND s.id=d.supplier_id
              JOIN compliance_requirements r ON r.organization_id=d.organization_id AND r.id=d.requirement_id
              WHERE r.enabled AND r.mandatory AND (r.country IS NULL OR r.country=s.country)
                AND v.state='APPROVED' AND (v.scan_status='CLEAN' OR (v.scan_status='DEVELOPMENT_ONLY' AND :development))
                AND v.expires_at<=transaction_timestamp()+interval '30 days'
            )
            INSERT INTO notification_jobs(organization_id,supplier_id,recipient_id,event_key,kind)
            SELECT c.organization_id,c.supplier_id,m.user_id,'expiry:'||c.id||':'||extract(epoch FROM c.expires_at)||':'||c.kind,c.kind
            FROM candidates c JOIN memberships m ON m.organization_id=c.organization_id
            WHERE m.role IN ('ADMIN','PROCUREMENT') OR (m.role='SUPPLIER' AND EXISTS(
              SELECT 1 FROM supplier_contacts x WHERE x.organization_id=c.organization_id AND x.supplier_id=c.supplier_id AND x.user_id=m.user_id))
            ON CONFLICT DO NOTHING
            """).param("development",validation.trustsDevelopmentEvidence()).update();
    }

    @Transactional
    @Scheduled(fixedDelayString="${supplyguard.operations.worker-ms:5000}",initialDelayString="${supplyguard.operations.worker-ms:5000}")
    public void process() {
        var jobs=db.sql("""
            SELECT id,organization_id,recipient_id,attempts FROM notification_jobs WHERE status='PENDING'
            AND available_at<=statement_timestamp() ORDER BY available_at,id LIMIT 20 FOR UPDATE SKIP LOCKED
            """).query((r,n)->new Job(r.getObject("id",UUID.class),r.getObject("organization_id",UUID.class),
                r.getObject("recipient_id",UUID.class),r.getInt("attempts"))).list();
        for (Job job:jobs) {
            String outcome;
            try {
                outcome=delivery.execute(tx->deliver(job));
            } catch (DataAccessException error) {
                outcome="FAILED";
            }
            int attempt=job.attempts()+1;
            String status="FAILED".equals(outcome)?(attempt==5?"DEAD":"PENDING"):outcome;
            db.sql("""
                UPDATE notification_jobs SET status=:status,attempts=:attempt,
                    available_at=statement_timestamp()+:delay*interval '1 second' WHERE id=:id
                """).param("status",status).param("attempt",attempt).param("delay",Math.min(3600,30*(1 << (attempt-1))))
                .param("id",job.id()).update();
            db.sql("INSERT INTO notification_attempts(job_id,attempt,outcome) VALUES(:id,:attempt,:outcome)")
                .param("id",job.id()).param("attempt",attempt).param("outcome",outcome).update();
        }
    }

    private String deliver(Job job) {
        int valid=db.sql("""
            SELECT count(*) FROM notification_jobs j JOIN memberships m
              ON m.organization_id=j.organization_id AND m.user_id=j.recipient_id
            WHERE j.id=:id AND (
              (j.kind='REVIEWER_ASSIGNED' AND m.role='REVIEWER') OR
              (j.kind NOT IN ('REVIEWER_ASSIGNED','DOCUMENT_CORRECTIONS') AND m.role IN ('ADMIN','PROCUREMENT')) OR
              (j.kind NOT IN ('REVIEWER_ASSIGNED','INVITATION_CREATED') AND m.role='SUPPLIER' AND EXISTS(
                SELECT 1 FROM supplier_contacts c WHERE c.organization_id=j.organization_id AND c.supplier_id=j.supplier_id AND c.user_id=m.user_id))
            )
            """).param("id",job.id()).query(Integer.class).single();
        if (valid==0) return "CANCELLED";
        db.sql("INSERT INTO notification_inbox(job_id,organization_id,recipient_id) VALUES(:id,:org,:recipient) ON CONFLICT DO NOTHING")
            .param("id",job.id()).param("org",job.org()).param("recipient",job.recipient()).update();
        if(emailEnabled) db.sql("""
            INSERT INTO notification_email_outbox(organization_id,notification_job_id,recipient_id)
            SELECT p.organization_id,j.id,p.user_id FROM notification_email_preferences p
            JOIN notification_jobs j ON j.organization_id=p.organization_id AND j.recipient_id=p.user_id
            WHERE j.id=:id AND p.organization_id=:org AND p.user_id=:recipient
              AND p.email_enabled AND p.verified_at IS NOT NULL AND p.email_address IS NOT NULL
            ON CONFLICT(organization_id,notification_job_id,recipient_id) DO NOTHING
            """).param("id",job.id()).param("org",job.org()).param("recipient",job.recipient()).update();
        return "DELIVERED";
    }

    private record Job(UUID id,UUID org,UUID recipient,int attempts) {}
}
