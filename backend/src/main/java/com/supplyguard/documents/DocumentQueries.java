package com.supplyguard.documents;

import static com.supplyguard.documents.DocumentModels.*;

import java.sql.ResultSet;
import java.sql.SQLException;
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
public class DocumentQueries {
    private static final String VERSION_COLUMNS = """
            v.id AS version_id, v.number, v.state, v.scan_status, v.filename, v.content_type,
            v.size_bytes, v.created_at, v.expires_at, v.reviewer_id
            """;
    public static final String COVERAGE = """
            CASE
                WHEN v.id IS NULL OR v.state = 'UPLOAD_EXPIRED' THEN 'MISSING'
                WHEN v.state = 'APPROVED' AND v.expires_at <= transaction_timestamp() THEN 'EXPIRED'
                WHEN v.state = 'APPROVED' AND (v.scan_status = 'CLEAN' OR (v.scan_status = 'DEVELOPMENT_ONLY' AND :development)) THEN 'VALID'
                WHEN v.state IN ('REJECTED','CHANGES_REQUESTED','REVOKED') THEN v.state
                ELSE 'PENDING'
            END
            """;
    private static final String CURRENT = """
            JOIN LATERAL (SELECT * FROM document_versions x WHERE x.document_id = d.id AND x.organization_id = d.organization_id
                          ORDER BY x.number DESC LIMIT 1) v ON true
            """;
    private static final String SELECT = """
            SELECT d.id, s.id AS supplier_id, s.name AS supplier_name, r.id AS requirement_id, r.name AS requirement_name,
            """ + VERSION_COLUMNS + ", " + COVERAGE + " AS coverage " + """
            FROM compliance_documents d
            JOIN suppliers s ON s.organization_id = d.organization_id AND s.id = d.supplier_id
            JOIN compliance_requirements r ON r.organization_id = d.organization_id AND r.id = d.requirement_id
            """ + CURRENT + """
            WHERE d.organization_id = :org
              AND (NOT :supplier_role OR EXISTS (SELECT 1 FROM supplier_contacts c
                  WHERE c.organization_id = d.organization_id AND c.supplier_id = d.supplier_id AND c.user_id = :user))
              AND (NOT :reviewer_role OR v.reviewer_id = :user)
            """;
    private final JdbcClient db;
    private final DocumentAccess access;
    private final DocumentValidation validation;

    DocumentQueries(JdbcClient db, DocumentAccess access, DocumentValidation validation) {
        this.db = db;
        this.access = access;
        this.validation = validation;
    }

    List<Supplier> suppliers(Jwt jwt, UUID org) {
        var member = access.member(jwt, org);
        return db.sql("""
                SELECT s.id, s.name FROM suppliers s WHERE s.organization_id = :org
                AND (NOT :supplier_role OR EXISTS (SELECT 1 FROM supplier_contacts c
                   WHERE c.organization_id = s.organization_id AND c.supplier_id = s.id AND c.user_id = :user))
                ORDER BY lower(s.name), s.id
                """).param("org", org).param("supplier_role", member.supplier()).param("user", member.id())
                .query((rs, row) -> new Supplier(rs.getObject("id", UUID.class), rs.getString("name"))).list();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Page list(Jwt jwt, UUID org, UUID supplier, State state, Integer expiresIn, boolean expired,
              String search, int page, int size) {
        var member = access.member(jwt, org);
        if (supplier != null) access.supplier(org, supplier, member);
        String criteria = """
                AND (strpos(lower(s.name), lower(:search)) > 0 OR strpos(lower(r.name), lower(:search)) > 0
                     OR strpos(lower(v.filename), lower(:search)) > 0)
                """ + (supplier != null ? " AND d.supplier_id = :supplier" : "")
                + (state != null ? " AND v.state = :state" : "")
                + (expired ? " AND v.state = 'APPROVED' AND v.expires_at <= transaction_timestamp()" : "")
                + (expiresIn != null ? """
                         AND v.state = 'APPROVED' AND v.expires_at > transaction_timestamp()
                         AND v.expires_at <= transaction_timestamp() + :days * interval '1 day'
                         AND (v.scan_status = 'CLEAN' OR (v.scan_status = 'DEVELOPMENT_ONLY' AND :development))
                        """ : "");
        String sql = SELECT + criteria;
        var count = listParams(scoped("SELECT COUNT(*) FROM (" + sql + ") d", org, member), supplier, state, expiresIn, search)
                .query(Long.class).single();
        var items = listParams(scoped(sql + " ORDER BY v.created_at DESC, d.id LIMIT :size OFFSET :offset", org, member),
                supplier, state, expiresIn, search).param("size", size).param("offset", (long) page * size)
                .query((rs, row) -> evidence(rs, member, true)).list();
        return new Page(items, page, size, count);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    List<RequirementCoverage> coverage(Jwt jwt, UUID org, UUID supplier) {
        var member = access.member(jwt, org);
        access.supplier(org, supplier, member);
        return db.sql("""
                SELECT r.id AS requirement_id, r.name AS requirement_name, r.mandatory, d.id,
                """ + COVERAGE + " AS coverage " + """
                FROM compliance_requirements r
                JOIN suppliers s ON s.organization_id = r.organization_id AND s.id = :supplier
                LEFT JOIN compliance_documents d ON d.organization_id = r.organization_id AND d.supplier_id = s.id AND d.requirement_id = r.id
                LEFT JOIN LATERAL (SELECT * FROM document_versions x
                   WHERE x.organization_id = d.organization_id AND x.document_id = d.id ORDER BY x.number DESC LIMIT 1) v ON true
                WHERE r.organization_id = :org AND r.enabled AND (r.country IS NULL OR r.country = s.country)
                  AND (NOT :reviewer_role OR r.reviewer_id = :user OR v.reviewer_id = :user)
                ORDER BY r.mandatory DESC, lower(r.name), r.id
                """).param("org", org).param("supplier", supplier).param("reviewer_role", member.reviewer())
                .param("user", member.id()).param("development", validation.isTrusted(Scan.DEVELOPMENT_ONLY))
                .query((rs, row) -> new RequirementCoverage(rs.getObject("requirement_id", UUID.class),
                        rs.getString("requirement_name"), rs.getBoolean("mandatory"), rs.getObject("id", UUID.class),
                        Coverage.valueOf(rs.getString("coverage")))).list();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Detail detail(Jwt jwt, UUID org, UUID id) {
        var member = access.member(jwt, org);
        Evidence current = evidence(org, id, member);
        var versions = db.sql("SELECT " + VERSION_COLUMNS + """
                FROM document_versions v WHERE v.organization_id = :org AND v.document_id = :id ORDER BY v.number DESC
                """).param("org", org).param("id", id)
                .query((rs, row) -> version(rs, member, current.current().id().equals(rs.getObject("version_id", UUID.class)))).list();
        Upload resume = member.supplier() ? db.sql("""
                SELECT id, expires_at FROM document_upload_sessions
                WHERE organization_id = :org AND version_id = :version AND created_by = :user
                  AND (status = 'OPEN' OR (status = 'FINALIZED' AND :validating))
                """).param("org", org).param("version", current.current().id()).param("user", member.id())
                .param("validating", current.current().state() == State.VALIDATING)
                .query((rs, row) -> new Upload(rs.getObject("id", UUID.class), id, current.current().id(),
                        current.current().number(), instant(rs, "expires_at"))).optional().orElse(null) : null;
        return new Detail(current, versions, history(org, id), resume);
    }

    List<History> history(Jwt jwt, UUID org, UUID id) {
        evidence(org, id, access.member(jwt, org));
        return history(org, id);
    }

    Evidence evidence(UUID org, UUID id, DocumentAccess.Member member) {
        return scoped(SELECT + " AND d.id = :id", org, member).param("id", id)
                .query((rs, row) -> evidence(rs, member, true)).optional().orElseThrow(DocumentAccess::missing);
    }

    boolean canPreview(DocumentAccess.Member member, State state, Scan scan) {
        return (member.supplier() || member.reviewer() || member.admin())
                && state != State.REVOKED && validation.isTrusted(scan);
    }

    private List<History> history(UUID org, UUID id) {
        return db.sql("""
                SELECT v.id, v.number, a.actor_id, a.action, a.before_state, a.after_state, a.reason, a.occurred_at
                FROM document_audit_events a JOIN document_versions v ON a.organization_id = v.organization_id AND a.version_id = v.id
                WHERE v.document_id = :id AND v.organization_id = :org ORDER BY a.occurred_at, a.id
                """).param("org", org).param("id", id).query((rs, row) -> new History(rs.getObject("id", UUID.class),
                        rs.getInt("number"), rs.getObject("actor_id", UUID.class), rs.getString("action"),
                        state(rs.getString("before_state")), state(rs.getString("after_state")),
                        rs.getString("reason"), instant(rs, "occurred_at"))).list();
    }

    private JdbcClient.StatementSpec scoped(String sql, UUID org, DocumentAccess.Member member) {
        return db.sql(sql).param("org", org).param("user", member.id()).param("supplier_role", member.supplier())
                .param("reviewer_role", member.reviewer()).param("development", validation.isTrusted(Scan.DEVELOPMENT_ONLY));
    }

    private static JdbcClient.StatementSpec listParams(JdbcClient.StatementSpec spec, UUID supplier, State state,
                                                        Integer expiresIn, String search) {
        spec.param("search", search.strip());
        if (supplier != null) spec.param("supplier", supplier);
        if (state != null) spec.param("state", state.name());
        if (expiresIn != null) spec.param("days", expiresIn);
        return spec;
    }

    private Evidence evidence(ResultSet rs, DocumentAccess.Member member, boolean latest) throws SQLException {
        return new Evidence(rs.getObject("id", UUID.class), rs.getObject("supplier_id", UUID.class), rs.getString("supplier_name"),
                rs.getObject("requirement_id", UUID.class), rs.getString("requirement_name"), version(rs, member, latest),
                Coverage.valueOf(rs.getString("coverage")));
    }

    private Version version(ResultSet rs, DocumentAccess.Member member, boolean latest) throws SQLException {
        State state = State.valueOf(rs.getString("state"));
        Scan scan = Scan.valueOf(rs.getString("scan_status"));
        return new Version(rs.getObject("version_id", UUID.class), rs.getInt("number"), state, scan,
                rs.getString("filename"), rs.getString("content_type"), rs.getInt("size_bytes"),
                instant(rs, "created_at"), instant(rs, "expires_at"), canPreview(member, state, scan),
                latest && state == State.PENDING_REVIEW && validation.isTrusted(scan) && member.reviewer()
                        && member.id().equals(rs.getObject("reviewer_id", UUID.class)));
    }

    static Instant instant(ResultSet rs, String field) throws SQLException {
        var value = rs.getObject(field, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static State state(String name) { return name == null ? null : State.valueOf(name); }
}
