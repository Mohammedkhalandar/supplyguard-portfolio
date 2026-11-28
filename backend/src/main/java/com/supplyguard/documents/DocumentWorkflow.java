package com.supplyguard.documents;

import static com.supplyguard.documents.DocumentModels.*;
import static org.springframework.http.HttpStatus.*;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class DocumentWorkflow {
    private static final Set<State> REVISABLE = Set.of(State.APPROVED, State.REJECTED, State.CHANGES_REQUESTED,
            State.REVOKED, State.UPLOAD_EXPIRED);
    private static final org.slf4j.Logger LOG = LoggerFactory.getLogger(DocumentWorkflow.class);
    private final JdbcClient db;
    private final DocumentAccess access;
    private final RequirementService requirements;
    private final DocumentQueries queries;
    private final DocumentStorage storage;
    private final DocumentValidation validation;

    DocumentWorkflow(JdbcClient db, DocumentAccess access, RequirementService requirements, DocumentQueries queries,
                     DocumentStorage storage, DocumentValidation validation) {
        this.db = db;
        this.access = access;
        this.requirements = requirements;
        this.queries = queries;
        this.storage = storage;
        this.validation = validation;
    }

    @Transactional
    Upload initiate(Jwt jwt, UUID org, UUID supplier, UUID requirement, UploadInput input) {
        var member = access.member(jwt, org);
        access.requireUploader(org, supplier, member);
        Requirement rule = requirements.find(org, requirement);
        boolean applicable = db.sql("""
                SELECT EXISTS (SELECT 1 FROM suppliers WHERE organization_id = :org AND id = :supplier
                               AND status = 'ACTIVE' AND (CAST(:country AS varchar) IS NULL OR country = :country))
                """).param("org", org).param("supplier", supplier).param("country", rule.country()).query(Boolean.class).single();
        if (!rule.enabled() || !applicable) throw conflict("REQUIREMENT_NOT_APPLICABLE", "This requirement does not apply to this active supplier.");
        boolean reviewerAvailable = db.sql("""
                SELECT EXISTS(SELECT 1 FROM memberships WHERE organization_id = :org AND user_id = :reviewer AND role = 'REVIEWER')
                """).param("org", org).param("reviewer", rule.reviewerId()).query(Boolean.class).single();
        if (!reviewerAvailable) throw conflict("REVIEWER_UNAVAILABLE", "Ask an administrator to assign an active workspace reviewer.");
        db.sql("""
                INSERT INTO compliance_documents(organization_id, supplier_id, requirement_id)
                VALUES (:org, :supplier, :requirement) ON CONFLICT DO NOTHING
                """).param("org", org).param("supplier", supplier).param("requirement", requirement).update();
        UUID document = db.sql("""
                SELECT id FROM compliance_documents WHERE organization_id = :org AND supplier_id = :supplier
                AND requirement_id = :requirement FOR UPDATE
                """).param("org", org).param("supplier", supplier).param("requirement", requirement).query(UUID.class).single();
        var current = db.sql("""
                SELECT number, state FROM document_versions WHERE organization_id = :org AND document_id = :doc
                ORDER BY number DESC LIMIT 1 FOR UPDATE
                """).param("org", org).param("doc", document)
                .query((rs, row) -> new Current(rs.getInt("number"), State.valueOf(rs.getString("state")))).optional();
        if (current.isPresent() && !REVISABLE.contains(current.get().state())) {
            throw conflict("VERSION_IN_PROGRESS", "Finish or cancel the current upload, or wait for its review.");
        }
        int number = current.map(version -> version.number() + 1).orElse(1);
        String filename = input.filename().strip();
        if (filename.isBlank() || filename.codePoints().anyMatch(ch -> Character.isISOControl(ch) || ch == '/' || ch == '\\')) {
            throw new DocumentFailure(BAD_REQUEST, "INVALID_FILENAME", "Use a filename without path separators or control characters.");
        }
        UUID version = db.sql("""
                INSERT INTO document_versions(organization_id, document_id, number, state, filename, size_bytes,
                  sha256, reviewer_id, created_by, validity_days)
                VALUES (:org, :document, :number, 'DRAFT', :filename, :size, :hash, :reviewer, :actor, :days) RETURNING id
                """).param("org", org).param("document", document).param("number", number).param("filename", filename)
                .param("size", input.sizeBytes()).param("hash", input.sha256()).param("reviewer", rule.reviewerId())
                .param("actor", member.id()).param("days", rule.validityDays()).query(UUID.class).single();
        Upload upload = db.sql("""
                INSERT INTO document_upload_sessions(organization_id, version_id, created_by, expires_at, status)
                VALUES (:org, :version, :actor, statement_timestamp() + interval '20 minutes', 'OPEN') RETURNING id, expires_at
                """).param("org", org).param("version", version).param("actor", member.id())
                .query((rs, row) -> new Upload(rs.getObject("id", UUID.class), document, version, number,
                        DocumentQueries.instant(rs, "expires_at"))).single();
        audit(org, version, member.id(), "UPLOAD_INITIATED", null, State.DRAFT, null);
        return upload;
    }

    @Transactional
    void upload(Jwt jwt, UUID org, UUID id, InputStream body) {
        var member = access.member(jwt, org);
        var upload = ownSession(org, id, member);
        ensureOpen(upload);
        if (upload.state() != State.DRAFT && upload.state() != State.UPLOADED) {
            throw conflict("INVALID_TRANSITION", "The document is no longer accepting upload bytes.");
        }
        byte[] bytes;
        try {
            bytes = body.readNBytes(MAX_BYTES + 1);
        } catch (IOException exception) {
            throw new DocumentFailure(BAD_REQUEST, "INVALID_UPLOAD_BODY", "The server could not read the upload.");
        }
        if (bytes.length > MAX_BYTES) throw tooLarge();
        String type = verify(bytes, upload.size(), upload.sha256());
        storage.write(upload.version(), bytes);
        if (upload.state() == State.DRAFT) {
            change(org, upload.version(), State.UPLOADED, Scan.WAITING, type, null);
            audit(org, upload.version(), member.id(), "BYTES_UPLOADED", State.DRAFT, State.UPLOADED, null);
        }
    }

    @Transactional
    Detail finalizeUpload(Jwt jwt, UUID org, UUID id) {
        var member = access.member(jwt, org);
        var upload = ownSession(org, id, member);
        if ("FINALIZED".equals(upload.status()) && upload.state() != State.VALIDATING) {
            return queries.detail(jwt, org, upload.document());
        }
        if (!"FINALIZED".equals(upload.status())) ensureOpen(upload);
        if (upload.state() != State.UPLOADED && upload.state() != State.VALIDATING) {
            throw conflict("UPLOAD_REQUIRED", "Upload verified bytes before finalizing.");
        }
        if (upload.state() == State.UPLOADED) {
            setSession(id, "FINALIZED");
            change(org, upload.version(), State.VALIDATING, Scan.WAITING, upload.type(), null);
            audit(org, upload.version(), member.id(), "VALIDATION_STARTED", State.UPLOADED, State.VALIDATING, null);
        }
        byte[] bytes = storage.read(upload.version());
        Scan scan;
        String verifiedType;
        try {
            verifiedType = verify(bytes, upload.size(), upload.sha256());
            scan = validation.scan(bytes);
        } catch (DocumentFailure invalid) {
            if (!UNPROCESSABLE_CONTENT.equals(invalid.status)) throw invalid;
            verifiedType = upload.type();
            scan = Scan.FAILED;
        }
        State next = switch (scan) {
            case CLEAN, DEVELOPMENT_ONLY -> State.PENDING_REVIEW;
            case FAILED, BLOCKED -> State.REJECTED;
            default -> State.VALIDATING;
        };
        if (next != State.VALIDATING) {
            change(org, upload.version(), next, scan, verifiedType, null);
            audit(org, upload.version(), member.id(), "VALIDATION_FINISHED", State.VALIDATING, next, scan.name());
        }
        return queries.detail(jwt, org, upload.document());
    }

    @Transactional
    void cancel(Jwt jwt, UUID org, UUID id) {
        var member = access.member(jwt, org);
        var upload = ownSession(org, id, member);
        if ("EXPIRED".equals(upload.status())) return;
        if (!"OPEN".equals(upload.status())) throw conflict("ALREADY_FINALIZED", "A finalized upload cannot be cancelled.");
        discard(org, upload, member.id(), "UPLOAD_CANCELLED");
    }

    @Transactional
    @Scheduled(fixedDelayString = "${supplyguard.documents.cleanup-delay-ms:60000}", initialDelayString = "${supplyguard.documents.cleanup-delay-ms:60000}")
    public void cleanup() {
        var expired = db.sql("""
                SELECT * FROM document_upload_sessions WHERE status = 'OPEN'
                AND expires_at <= statement_timestamp() ORDER BY expires_at LIMIT 20 FOR UPDATE SKIP LOCKED
                """).query((rs, row) -> new Expiring(rs.getObject("organization_id", UUID.class), rs.getObject("id", UUID.class))).list();
        for (var entry : expired) {
            try {
                discard(entry.org(), lockSession(entry.org(), entry.id()), null, "UPLOAD_EXPIRED");
            } catch (DocumentFailure failure) {
                if (!SERVICE_UNAVAILABLE.equals(failure.status)) throw failure;
                LOG.warn("Unable to clean up expired document session {}", entry.id());
            }
        }
    }

    @Transactional
    Detail decide(Jwt jwt, UUID org, UUID document, UUID version, DecisionInput input) {
        var member = access.member(jwt, org);
        if (!member.reviewer() && !(member.admin() && input.decision() == Decision.REVOKED)) {
            throw DocumentAccess.forbidden();
        }
        queries.evidence(org, document, member);
        db.sql("SELECT id FROM compliance_documents WHERE organization_id = :org AND id = :doc FOR UPDATE")
                .param("org", org).param("doc", document).query(UUID.class).single();
        var existing = db.sql("""
                SELECT id, state, scan_status, content_type, expires_at, validity_days, reviewer_id FROM document_versions
                WHERE organization_id = :org AND document_id = :doc ORDER BY number DESC LIMIT 1 FOR UPDATE
                """).param("org", org).param("doc", document).query((rs, row) -> new ReviewTarget(
                        rs.getObject("id", UUID.class), State.valueOf(rs.getString("state")), Scan.valueOf(rs.getString("scan_status")),
                        rs.getString("content_type"), DocumentQueries.instant(rs, "expires_at"),
                        rs.getObject("validity_days", Integer.class), rs.getObject("reviewer_id", UUID.class))).single();
        if (member.reviewer() && !member.id().equals(existing.reviewer())) throw DocumentAccess.missing();
        if (!existing.id().equals(version)) throw conflict("STALE_VERSION", "Reload the current document version before deciding.");
        boolean revoke = input.decision() == Decision.REVOKED;
        State required = revoke ? State.APPROVED : State.PENDING_REVIEW;
        if (existing.state() != required || (!revoke && !validation.isTrusted(existing.scan()))) {
            throw conflict("INVALID_TRANSITION", "The current document state does not allow this decision.");
        }
        State next = State.valueOf(input.decision().name());
        Instant expires = revoke ? existing.expires() : expiration(input, existing.days());
        String reason = input.reason().strip();
        UUID review = db.sql("""
                INSERT INTO document_reviews(organization_id, version_id, reviewer_id, decision)
                VALUES (:org, :version, :actor, :decision) RETURNING id
                """).param("org", org).param("version", version).param("actor", member.id())
                .param("decision", next.name()).query(UUID.class).single();
        db.sql("INSERT INTO document_review_comments(organization_id, review_id, body) VALUES (:org, :review, :body)")
                .param("org", org).param("review", review).param("body", reason).update();
        change(org, version, next, existing.scan(), existing.type(), expires);
        audit(org, version, member.id(), "REVIEW_DECISION", existing.state(), next, reason);
        return queries.detail(jwt, org, document);
    }

    @Transactional
    Content content(Jwt jwt, UUID org, UUID document, UUID version) {
        var member = access.member(jwt, org);
        queries.evidence(org, document, member);
        var stored = db.sql("""
                SELECT state, scan_status, filename, content_type, size_bytes, sha256 FROM document_versions
                WHERE organization_id = :org AND document_id = :doc AND id = :version FOR SHARE
                """).param("org", org).param("doc", document).param("version", version)
                .query((rs, row) -> new Stored(State.valueOf(rs.getString("state")), Scan.valueOf(rs.getString("scan_status")),
                        rs.getString("filename"), rs.getString("content_type"), rs.getInt("size_bytes"), rs.getString("sha256")))
                .optional().orElseThrow(DocumentAccess::missing);
        if (!queries.canPreview(member, stored.state(), stored.scan())) throw DocumentAccess.forbidden();
        byte[] bytes = storage.read(version);
        if (!stored.type().equals(verify(bytes, stored.size(), stored.hash()))) throw DocumentStorage.unavailable();
        return new Content(stored.filename(), stored.type(), bytes);
    }

    private UploadSession ownSession(UUID org, UUID id, DocumentAccess.Member member) {
        var upload = lockSession(org, id);
        access.requireUploader(org, upload.supplier(), member);
        if (!member.id().equals(upload.creator())) throw DocumentAccess.missing();
        return upload;
    }

    private UploadSession lockSession(UUID org, UUID id) {
        return db.sql("""
                SELECT u.id, u.status, u.created_by, u.expires_at <= statement_timestamp() AS expired, v.id AS version_id,
                  v.state, v.content_type, v.size_bytes, v.sha256, d.id AS document_id, d.supplier_id
                FROM document_upload_sessions u JOIN document_versions v ON v.organization_id = u.organization_id AND v.id = u.version_id
                JOIN compliance_documents d ON d.organization_id = v.organization_id AND d.id = v.document_id
                WHERE u.organization_id = :org AND u.id = :id FOR UPDATE OF u, v
                """).param("org", org).param("id", id).query((rs, row) -> new UploadSession(
                        id, rs.getString("status"), rs.getObject("created_by", UUID.class), rs.getBoolean("expired"),
                        rs.getObject("version_id", UUID.class), rs.getObject("document_id", UUID.class),
                        rs.getObject("supplier_id", UUID.class), State.valueOf(rs.getString("state")),
                        rs.getString("content_type"), rs.getInt("size_bytes"), rs.getString("sha256")))
                .optional().orElseThrow(DocumentAccess::missing);
    }

    private void discard(UUID org, UploadSession upload, UUID actor, String action) {
        storage.delete(upload.version());
        setSession(upload.id(), "EXPIRED");
        change(org, upload.version(), State.UPLOAD_EXPIRED, Scan.WAITING, upload.type(), null);
        audit(org, upload.version(), actor, action, upload.state(), State.UPLOAD_EXPIRED, null);
    }

    private static void ensureOpen(UploadSession upload) {
        if (upload.expired() || "EXPIRED".equals(upload.status())) {
            throw new DocumentFailure(GONE, "UPLOAD_EXPIRED", "This upload session expired. Start a new upload.");
        }
        if (!"OPEN".equals(upload.status())) throw conflict("ALREADY_FINALIZED", "This upload session was already finalized.");
    }

    private void setSession(UUID id, String status) {
        db.sql("UPDATE document_upload_sessions SET status = :status WHERE id = :id")
                .param("id", id).param("status", status).update();
    }

    private void change(UUID org, UUID id, State state, Scan scan, String type, Instant expires) {
        db.sql("""
                UPDATE document_versions SET state = :state, scan_status = :scan, content_type = :type, expires_at = :expires
                WHERE organization_id = :org AND id = :id
                """).param("org", org).param("id", id).param("state", state.name()).param("scan", scan.name())
                .param("type", type).param("expires", expires == null ? null : OffsetDateTime.ofInstant(expires, ZoneOffset.UTC)).update();
    }

    private void audit(UUID org, UUID version, UUID actor, String action, State before, State after, String reason) {
        db.sql("""
                INSERT INTO document_audit_events(organization_id, version_id, actor_id, action, before_state, after_state, reason)
                VALUES (:org, :version, :actor, :action, :before, :after, :reason)
                """).param("org", org).param("version", version).param("actor", actor).param("action", action)
                .param("before", before == null ? null : before.name()).param("after", after.name()).param("reason", reason).update();
    }

    private static String verify(byte[] bytes, int size, String hash) {
        if (bytes.length != size || !DocumentValidation.sha256(bytes).equals(hash)) {
            throw new DocumentFailure(UNPROCESSABLE_CONTENT, "CHECKSUM_MISMATCH", "The upload size or SHA-256 checksum does not match the session.");
        }
        return DocumentValidation.contentType(bytes);
    }

    private static Instant expiration(DecisionInput input, Integer policyDays) {
        if (input.decision() != Decision.APPROVED) {
            if (input.validUntil() != null) throw new DocumentFailure(BAD_REQUEST, "INVALID_EXPIRATION", "Only approval can set validity.");
            return null;
        }
        Instant now = Instant.now();
        Instant policy = policyDays == null ? null : now.plus(policyDays, ChronoUnit.DAYS);
        if (input.validUntil() == null) return policy;
        if (input.validUntil().getYear() > 9999 || input.validUntil().getYear() < 1970) {
            throw new DocumentFailure(BAD_REQUEST, "INVALID_EXPIRATION", "Enter a valid calendar date.");
        }
        Instant requested = input.validUntil().plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        if (!requested.isAfter(now)) {
            throw new DocumentFailure(BAD_REQUEST, "INVALID_EXPIRATION", "The end date must be today or later in UTC.");
        }
        return policy != null && policy.isBefore(requested) ? policy : requested;
    }

    private static DocumentFailure tooLarge() {
        return new DocumentFailure(PAYLOAD_TOO_LARGE, "UPLOAD_TOO_LARGE", "Upload a file no larger than 10 MiB.");
    }

    private static DocumentFailure conflict(String code, String message) { return new DocumentFailure(CONFLICT, code, message); }
    private record Current(int number, State state) {}
    private record Expiring(UUID org, UUID id) {}
    private record UploadSession(UUID id, String status, UUID creator, boolean expired, UUID version, UUID document,
                                 UUID supplier, State state, String type, int size, String sha256) {}
    private record ReviewTarget(UUID id, State state, Scan scan, String type, Instant expires, Integer days, UUID reviewer) {}
    private record Stored(State state, Scan scan, String filename, String type, int size, String hash) {}
}
