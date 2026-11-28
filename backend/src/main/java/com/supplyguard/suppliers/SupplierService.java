package com.supplyguard.suppliers;

import static com.supplyguard.suppliers.SupplierDtos.*;
import static org.springframework.http.HttpStatus.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class SupplierService {
    private static final String COLUMNS = "id, name, contact_email, country, status, version, created_at, updated_at";
    private static final RowMapper<Supplier> SUPPLIER = (rs, row) -> new Supplier(
            rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("contact_email"),
            rs.getString("country"), Status.valueOf(rs.getString("status")), rs.getLong("version"),
            instant(rs, "created_at"), instant(rs, "updated_at"));
    private static final RowMapper<Invitation> INVITATION = (rs, row) -> new Invitation(
            rs.getObject("id", UUID.class), rs.getString("email"),
            instant(rs, "expires_at"), instant(rs, "accepted_at"));
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient db;
    private final String frontendOrigin;

    SupplierService(JdbcClient db, @Value("${supplyguard.frontend-origin}") String frontendOrigin) {
        this.db = db;
        this.frontendOrigin = frontendOrigin;
    }

    List<Workspace> workspaces(Jwt jwt) {
        var identity = identity(jwt);
        return db.sql("""
                SELECT o.id, o.name, m.role FROM app_users u
                JOIN memberships m ON m.user_id = u.id
                JOIN organizations o ON o.id = m.organization_id
                WHERE u.oidc_issuer = :issuer AND u.oidc_subject = :subject
                ORDER BY lower(o.name), o.id
                """).param("issuer", identity.issuer()).param("subject", identity.subject())
                .query((rs, row) -> new Workspace(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("role"), canWrite(rs.getString("role")))).list();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Page list(Jwt jwt, UUID org, int page, int size, String search, Status status, Sort sort) {
        authorize(jwt, org, false);
        String where = """
                 FROM suppliers WHERE organization_id = :org
                   AND (strpos(lower(name), lower(:search)) > 0 OR strpos(lower(contact_email), lower(:search)) > 0)
                   AND status IN (:statuses)
                """;
        var statuses = status == null ? List.of("ACTIVE", "INACTIVE") : List.of(status.name());
        var params = java.util.Map.of("org", org, "search", search.strip(), "statuses", statuses);
        long count = db.sql("SELECT count(*)" + where).params(params).query(Long.class).single();
        var items = db.sql("SELECT " + COLUMNS + where + " ORDER BY " + sort.sql + " LIMIT :size OFFSET :offset")
                .params(params).param("size", size).param("offset", (long) page * size).query(SUPPLIER).list();
        return new Page(items, page, size, count);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Supplier details(Jwt jwt, UUID org, UUID supplier) {
        authorize(jwt, org, false);
        return find(org, supplier);
    }

    @Transactional
    Supplier create(Jwt jwt, UUID org, Create input) {
        UUID actor = authorize(jwt, org, true);
        try {
            var supplier = db.sql("""
                    INSERT INTO suppliers (organization_id, name, contact_email, country, status)
                    VALUES (:org, :name, :email, :country, 'ACTIVE') RETURNING
                    """ + COLUMNS).param("org", org).param("name", input.name().strip())
                    .param("email", normalizeEmail(input.contactEmail())).param("country", input.country())
                    .query(SUPPLIER).single();
            audit(org, supplier.id(), actor, "SUPPLIER_CREATED");
            return supplier;
        } catch (DuplicateKeyException exception) {
            throw error(CONFLICT, "DUPLICATE_SUPPLIER", "A supplier with this name already exists in this workspace.");
        }
    }

    @Transactional
    Supplier update(Jwt jwt, UUID org, UUID supplier, Update input) {
        UUID actor = authorize(jwt, org, true);
        try {
            var updated = db.sql("""
                    UPDATE suppliers SET name = :name, contact_email = :email, country = :country,
                        status = :status, version = version + 1, updated_at = statement_timestamp()
                    WHERE organization_id = :org AND id = :supplier AND version = :version RETURNING
                    """ + COLUMNS).param("org", org).param("supplier", supplier).param("version", input.version())
                    .param("name", input.name().strip()).param("email", normalizeEmail(input.contactEmail()))
                    .param("country", input.country()).param("status", input.status().name())
                    .query(SUPPLIER).optional().orElseThrow(() -> {
                        find(org, supplier);
                        return error(CONFLICT, "STALE_SUPPLIER", "This supplier changed. Reload it before saving again.");
                    });
            audit(org, supplier, actor, "SUPPLIER_UPDATED");
            return updated;
        } catch (DuplicateKeyException exception) {
            throw error(CONFLICT, "DUPLICATE_SUPPLIER", "A supplier with this name already exists in this workspace.");
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    List<Invitation> invitations(Jwt jwt, UUID org, UUID supplier) {
        authorize(jwt, org, false);
        find(org, supplier);
        return db.sql("""
                SELECT id, email, expires_at, accepted_at FROM supplier_invitations
                WHERE organization_id = :org AND supplier_id = :supplier
                ORDER BY created_at DESC, id DESC LIMIT 50
                """).param("org", org).param("supplier", supplier).query(INVITATION).list();
    }

    @Transactional
    CreatedInvitation invite(Jwt jwt, UUID org, UUID supplier) {
        UUID actor = authorize(jwt, org, true);
        Supplier recipient = find(org, supplier);
        if (recipient.status() != Status.ACTIVE) {
            throw error(CONFLICT, "INACTIVE_SUPPLIER", "Activate the supplier before creating an invitation.");
        }
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        var invitation = db.sql("""
                INSERT INTO supplier_invitations (organization_id, supplier_id, email, token_hash, created_by, expires_at)
                VALUES (:org, :supplier, :email, :hash, :actor, now() + interval '72 hours')
                RETURNING id, email, expires_at, accepted_at
                """).param("org", org).param("supplier", supplier).param("email", recipient.contactEmail())
                .param("hash", hash(token)).param("actor", actor).query(INVITATION).single();
        audit(org, supplier, actor, "INVITATION_CREATED");
        String url = frontendOrigin + "/invite#" + token;
        return new CreatedInvitation(invitation, new EmailPreview(invitation.email(),
                "Supplyguard supplier invitation", "Open this link and sign in with the invited email address. "
                + "The invitation expires after 72 hours.\n\n" + url, url));
    }

    @Transactional
    void accept(Jwt jwt, String token) {
        var identity = identity(jwt);
        String email = jwt.getClaimAsString("email");
        if (!Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified")) || email == null || email.isBlank()) {
            throw error(FORBIDDEN, "VERIFIED_EMAIL_REQUIRED", "Sign in with a verified email address.");
        }
        var invitation = db.sql("""
                SELECT i.id, i.organization_id, i.supplier_id FROM supplier_invitations i
                JOIN suppliers s ON s.organization_id = i.organization_id AND s.id = i.supplier_id
                WHERE i.token_hash = :hash AND i.email = :email AND i.accepted_at IS NULL
                  AND i.expires_at > statement_timestamp() AND s.status = 'ACTIVE'
                FOR UPDATE OF i FOR SHARE OF s
                """).param("hash", hash(token)).param("email", normalizeEmail(email))
                .query((rs, row) -> new InvitationKey(rs.getObject("id", UUID.class),
                        rs.getObject("organization_id", UUID.class), rs.getObject("supplier_id", UUID.class)))
                .optional().orElseThrow(SupplierService::unavailableInvitation);
        UUID user = db.sql("""
                INSERT INTO app_users (oidc_issuer, oidc_subject) VALUES (:issuer, :subject)
                ON CONFLICT (oidc_issuer, oidc_subject) DO UPDATE SET oidc_subject = EXCLUDED.oidc_subject
                RETURNING id
                """).param("issuer", identity.issuer()).param("subject", identity.subject()).query(UUID.class).single();
        int consumed = db.sql("""
                UPDATE supplier_invitations SET accepted_at = statement_timestamp(), accepted_by = :user
                WHERE id = :id AND organization_id = :org AND accepted_at IS NULL AND expires_at > statement_timestamp()
                """).param("user", user).param("id", invitation.id()).param("org", invitation.org()).update();
        if (consumed != 1) throw unavailableInvitation();
        db.sql("""
                INSERT INTO memberships (organization_id, user_id, role)
                VALUES (:org, :user, 'SUPPLIER') ON CONFLICT DO NOTHING
                """).param("org", invitation.org()).param("user", user).update();
        db.sql("""
                INSERT INTO supplier_contacts (organization_id, supplier_id, user_id)
                VALUES (:org, :supplier, :user) ON CONFLICT DO NOTHING
                """).param("org", invitation.org()).param("supplier", invitation.supplier()).param("user", user).update();
        audit(invitation.org(), invitation.supplier(), user, "INVITATION_ACCEPTED");
    }

    private Supplier find(UUID org, UUID supplier) {
        return db.sql("SELECT " + COLUMNS + " FROM suppliers WHERE organization_id = :org AND id = :supplier")
                .param("org", org).param("supplier", supplier).query(SUPPLIER).optional()
                .orElseThrow(() -> error(NOT_FOUND, "SUPPLIER_NOT_FOUND", "Supplier not found."));
    }

    private UUID authorize(Jwt jwt, UUID org, boolean write) {
        var identity = identity(jwt);
        var membership = db.sql("""
                SELECT u.id, m.role FROM app_users u JOIN memberships m ON m.user_id = u.id
                WHERE m.organization_id = :org AND u.oidc_issuer = :issuer AND u.oidc_subject = :subject
                """ + (write ? " FOR SHARE OF m" : "")).param("org", org).param("issuer", identity.issuer())
                .param("subject", identity.subject())
                .query((rs, row) -> new Membership(rs.getObject("id", UUID.class), rs.getString("role")))
                .optional().orElseThrow(() -> error(NOT_FOUND, "WORKSPACE_NOT_FOUND", "Workspace not found."));
        if (!canWrite(membership.role()) && (write || !"REVIEWER".equals(membership.role()))) {
            throw error(FORBIDDEN, "INSUFFICIENT_ROLE", "Your workspace role does not allow this action.");
        }
        return membership.user();
    }

    private void audit(UUID org, UUID supplier, UUID actor, String type) {
        db.sql("""
                INSERT INTO supplier_audit_events (organization_id, supplier_id, actor_id, event_type)
                VALUES (:org, :supplier, :actor, :type)
                """).param("org", org).param("supplier", supplier).param("actor", actor).param("type", type).update();
    }

    private static Identity identity(Jwt jwt) {
        if (jwt.getIssuer() == null || jwt.getSubject() == null || jwt.getSubject().isBlank()) {
            throw error(UNAUTHORIZED, "INVALID_IDENTITY", "A valid issuer and subject are required.");
        }
        return new Identity(jwt.getIssuer().toString(), jwt.getSubject());
    }

    private static boolean canWrite(String role) {
        return "ADMIN".equals(role) || "PROCUREMENT".equals(role);
    }

    private static String normalizeEmail(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static SupplierErrors.Failure unavailableInvitation() {
        return error(NOT_FOUND, "INVITATION_UNAVAILABLE", "This invitation is unavailable for the signed-in account.");
    }

    private static SupplierErrors.Failure error(org.springframework.http.HttpStatus status, String code, String detail) {
        return new SupplierErrors.Failure(status, code, detail);
    }

    private record Identity(String issuer, String subject) {}
    private record Membership(UUID user, String role) {}
    private record InvitationKey(UUID id, UUID org, UUID supplier) {}
}
