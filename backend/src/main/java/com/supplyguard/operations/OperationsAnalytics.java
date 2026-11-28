package com.supplyguard.operations;

import com.supplyguard.documents.DocumentQueries;
import com.supplyguard.documents.DocumentValidation;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class OperationsAnalytics {
    private static final String BASE="""
        WITH policy AS (SELECT max(version) AS version FROM approval_policy_versions WHERE organization_id=:org),
        suppliers_scope AS (SELECT id,name,country,status FROM suppliers WHERE organization_id=:org),
        evidence AS (
          SELECT s.id AS supplier,s.name AS supplier_name,r.id AS requirement,r.name AS requirement_name,
                 d.id AS document,v.expires_at,
        """+DocumentQueries.COVERAGE+"""
            AS coverage
          FROM suppliers_scope s JOIN compliance_requirements r ON r.organization_id=:org AND r.enabled AND r.mandatory
            AND (r.country IS NULL OR r.country=s.country)
          LEFT JOIN compliance_documents d ON d.organization_id=:org AND d.supplier_id=s.id AND d.requirement_id=r.id
          LEFT JOIN LATERAL (SELECT * FROM document_versions x WHERE x.organization_id=:org AND x.document_id=d.id ORDER BY x.number DESC LIMIT 1) v ON true
        ), evidence_totals AS (
          SELECT supplier,count(*) FILTER(WHERE coverage NOT IN ('VALID','PENDING')) AS blockers,
            count(*) FILTER(WHERE coverage='PENDING') AS pending FROM evidence GROUP BY supplier
        ), latest_approval AS (
          SELECT DISTINCT ON(r.supplier_id) r.* FROM supplier_approval_requests r CROSS JOIN policy p
          WHERE r.organization_id=:org AND r.policy_version=p.version ORDER BY r.supplier_id,r.submitted_at DESC,r.id DESC
        ), supplier_status AS (
          SELECT s.id,s.name, CASE
            WHEN z.id IS NOT NULL THEN 'SUSPENDED'
            WHEN s.status<>'ACTIVE' OR a.status IS NULL OR a.status NOT IN ('PENDING','APPROVED') OR COALESCE(e.blockers,0)>0 THEN 'INELIGIBLE'
            WHEN a.status='PENDING' OR COALESCE(e.pending,0)>0 THEN 'PENDING_REVIEW'
            ELSE 'ELIGIBLE' END AS status
          FROM suppliers_scope s LEFT JOIN latest_approval a ON a.supplier_id=s.id
          LEFT JOIN evidence_totals e ON e.supplier=s.id
          LEFT JOIN supplier_suspensions z ON z.organization_id=:org AND z.supplier_id=s.id AND z.reinstated_at IS NULL
        ), queue AS (
          SELECT a.id,a.supplier_id,s.name,a.submitted_at,stage.reviewer_id
          FROM latest_approval a JOIN suppliers_scope s ON s.id=a.supplier_id
          JOIN LATERAL (SELECT st.reviewer_id FROM supplier_approval_steps st WHERE st.organization_id=:org AND st.request_id=a.id
            AND NOT EXISTS (SELECT 1 FROM supplier_approval_decisions d WHERE d.organization_id=:org AND d.step_id=st.id)
            ORDER BY st.step_number LIMIT 1) stage ON true WHERE a.status='PENDING'
        )
        """;
    private static final String EXPIRING="coverage='VALID' AND expires_at>transaction_timestamp() AND expires_at<=transaction_timestamp()+:days*interval '1 day'";
    private static final String ACTIVITY="""
        WITH events AS (
          SELECT 'supplier:'||id AS id,supplier_id,actor_id,event_type AS kind,occurred_at FROM supplier_audit_events WHERE organization_id=:org
          UNION ALL SELECT 'approval:'||id,supplier_id,actor_id,action,occurred_at FROM supplier_approval_audit_events WHERE organization_id=:org
          UNION ALL SELECT 'document:'||a.id,d.supplier_id,a.actor_id,a.action,a.occurred_at FROM document_audit_events a
          LEFT JOIN document_versions v ON v.organization_id=a.organization_id AND v.id=a.version_id
          LEFT JOIN compliance_documents d ON d.organization_id=v.organization_id AND d.id=v.document_id
          WHERE a.organization_id=:org
        )
        SELECT e.*,s.name FROM events e LEFT JOIN suppliers s ON s.organization_id=:org AND s.id=e.supplier_id
        ORDER BY e.occurred_at DESC,e.id DESC LIMIT :limit OFFSET :offset
        """;
    private final JdbcClient db;
    private final OperationsAccess access;
    private final DocumentValidation validation;
    OperationsAnalytics(JdbcClient db,OperationsAccess access,DocumentValidation validation) {
        this.db=db;this.access=access;this.validation=validation;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Dashboard dashboard(Jwt jwt,UUID org,int days) {
        access.employee(jwt,org);
        var counts=query(BASE+"""
            SELECT (SELECT count(*) FROM supplier_status WHERE status='ELIGIBLE') eligible,
                   (SELECT count(*) FROM supplier_status WHERE status='INELIGIBLE') ineligible,
                   (SELECT count(*) FROM supplier_status WHERE status='SUSPENDED') suspended,
                   (SELECT count(*) FROM supplier_status WHERE status='PENDING_REVIEW') pending_review,
                   (SELECT count(*) FROM queue) pending,
                   (SELECT count(*) FROM queue WHERE submitted_at<=transaction_timestamp()-interval '7 days') overdue,
                   (SELECT count(*) FROM evidence WHERE coverage='MISSING') missing,
                   (SELECT count(*) FROM evidence WHERE coverage='EXPIRED') expired,
                   (SELECT count(*) FROM evidence WHERE
            """+EXPIRING+") expiring, transaction_timestamp() AS evaluated_at",org).param("days",days)
            .query((r,n)->new Counts(r.getLong("eligible"),r.getLong("ineligible"),r.getLong("suspended"),r.getLong("pending_review"),
                r.getLong("pending"),r.getLong("overdue"),r.getLong("missing"),r.getLong("expired"),r.getLong("expiring"),at(r,"evaluated_at"))).single();
        var coverage=buckets(BASE+"SELECT coverage AS label,count(*) AS total FROM evidence GROUP BY coverage ORDER BY coverage",org);
        var workload=buckets(BASE+"""
            SELECT COALESCE(CAST(reviewer_id AS text),'Unassigned') AS label,count(*) AS total
            FROM queue GROUP BY reviewer_id ORDER BY total DESC,label LIMIT 25
            """,org);
        var risk=buckets("""
            WITH latest AS (SELECT DISTINCT ON(supplier_id) score FROM supplier_risk_assessments WHERE organization_id=:org
               ORDER BY supplier_id,assessed_at DESC,id DESC)
            SELECT concat((score/25)*25,'-',least((score/25)*25+24,100)) AS label,count(*) AS total
            FROM latest GROUP BY score/25 ORDER BY score/25
            """,org);
        var trend=buckets("""
            SELECT to_char(assessed_at AT TIME ZONE 'UTC','YYYY-MM-DD') AS label,count(*) AS total
            FROM supplier_risk_assessments WHERE organization_id=:org AND assessed_at>=transaction_timestamp()-interval '30 days'
            GROUP BY label ORDER BY label
            """,org);
        var expiry=query(BASE+"SELECT to_char(expires_at AT TIME ZONE 'UTC','YYYY-MM-DD') AS label,count(*) AS total FROM evidence WHERE "
            +EXPIRING+" GROUP BY label ORDER BY label",org).param("days",days).query(OperationsAnalytics::bucket).list();
        return new Dashboard(counts,coverage,workload,risk,trend,expiry,activityRows(org,0,5));
    }

    List<Event> activity(Jwt jwt,UUID org,int page,int size) {
        access.employee(jwt,org);
        return activityRows(org,page,size);
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    List<Drill> records(Jwt jwt,UUID org,Filter filter,int days,int page,int size) {
        access.employee(jwt,org);
        String sql=switch(filter) {
            case ELIGIBLE,INELIGIBLE,SUSPENDED,PENDING_REVIEW -> """
                SELECT id AS supplier,name,status AS detail,NULL::uuid AS document FROM supplier_status WHERE status=:filter
                ORDER BY lower(name),supplier
                """;
            case PENDING,OVERDUE -> """
                SELECT supplier_id AS supplier,name,CASE WHEN reviewer_id IS NULL THEN 'UNASSIGNED' ELSE 'ASSIGNED' END AS detail,
                      NULL::uuid AS document FROM queue
                """+(filter==Filter.OVERDUE?" WHERE submitted_at<=transaction_timestamp()-interval '7 days' ":" ")
                +"ORDER BY submitted_at,id";
            case MISSING,EXPIRED,EXPIRING -> """
                SELECT supplier,supplier_name AS name,requirement_name AS detail,document FROM evidence WHERE
                """+(filter==Filter.EXPIRING?EXPIRING:"coverage=:filter")+" ORDER BY expires_at NULLS LAST,supplier,requirement";
        };
        return query(BASE+sql+" LIMIT :limit OFFSET :offset",org).param("filter",filter.name()).param("days",days)
            .param("limit",size).param("offset",(long)page*size).query((r,n)->new Drill(r.getObject("supplier",UUID.class),
                r.getString("name"),r.getString("detail"),r.getObject("document",UUID.class))).list();
    }

    private List<Event> activityRows(UUID org,int page,int size) {
        return db.sql(ACTIVITY).param("org",org).param("limit",size).param("offset",(long)page*size)
            .query((r,n)->new Event(r.getString("id"),r.getObject("supplier_id",UUID.class),r.getString("name"),
                        r.getObject("actor_id",UUID.class),r.getString("kind"),at(r,"occurred_at"))).list();
    }
    private JdbcClient.StatementSpec query(String sql,UUID org) {
        return db.sql(sql).param("org",org).param("development",validation.trustsDevelopmentEvidence());
    }
    private List<Bucket> buckets(String sql,UUID org) { return query(sql,org).query(OperationsAnalytics::bucket).list(); }
    private static Bucket bucket(java.sql.ResultSet r,int n) throws java.sql.SQLException { return new Bucket(r.getString("label"),r.getLong("total")); }
    static Instant at(java.sql.ResultSet r,String field) throws java.sql.SQLException {
        OffsetDateTime value=r.getObject(field,OffsetDateTime.class);
        return value==null?null:value.toInstant();
    }

    enum Filter { ELIGIBLE,INELIGIBLE,SUSPENDED,PENDING_REVIEW,PENDING,OVERDUE,MISSING,EXPIRED,EXPIRING }
    record Counts(long eligible,long ineligible,long suspended,long pendingReview,long pending,long overdue,long missing,long expired,long expiring,Instant evaluatedAt) {}
    record Bucket(String label,long total) {}
    record Event(String id,UUID supplierId,String supplierName,UUID actorId,String kind,Instant occurredAt) {}
    record Drill(UUID supplierId,String name,String detail,UUID documentId) {}
    record Dashboard(Counts counts,List<Bucket> coverage,List<Bucket> workload,List<Bucket> risk,List<Bucket> trend,List<Bucket> expiry,List<Event> activity) {}
}
