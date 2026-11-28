package com.supplyguard.documents;

import static org.springframework.http.HttpStatus.*;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
class DocumentAccess {
    private final JdbcClient db;

    DocumentAccess(JdbcClient db) { this.db = db; }

    List<DocumentModels.Workspace> workspaces(Jwt jwt) {
        return db.sql("""
                SELECT o.id, o.name, m.role FROM memberships m
                JOIN organizations o ON o.id = m.organization_id
                JOIN app_users u ON u.id = m.user_id
                WHERE u.oidc_issuer = :issuer AND u.oidc_subject = :subject
                ORDER BY lower(o.name), o.id
                """).param("issuer", issuer(jwt)).param("subject", subject(jwt))
                .query((rs, row) -> new DocumentModels.Workspace(rs.getObject("id", UUID.class),
                        rs.getString("name"), rs.getString("role"))).list();
    }

    Member member(Jwt jwt, UUID org) {
        return db.sql("""
                SELECT u.id, m.role FROM memberships m JOIN app_users u ON m.user_id = u.id
                WHERE m.organization_id = :org AND u.oidc_issuer = :issuer AND u.oidc_subject = :subject
                """).param("org", org).param("issuer", issuer(jwt)).param("subject", subject(jwt))
                .query((rs, row) -> new Member(rs.getObject("id", UUID.class), rs.getString("role")))
                .optional().orElseThrow(DocumentAccess::missing);
    }

    boolean isContact(UUID org, UUID supplier, Member member) {
        return db.sql("""
                SELECT EXISTS(SELECT 1 FROM supplier_contacts
                 WHERE organization_id = :org AND supplier_id = :supplier AND user_id = :user)
                """).param("org", org).param("supplier", supplier).param("user", member.id()).query(Boolean.class).single();
    }

    void supplier(UUID org, UUID supplier, Member member) {
        boolean exists = db.sql("SELECT EXISTS(SELECT 1 FROM suppliers WHERE organization_id = :org AND id = :supplier)")
                .param("org", org).param("supplier", supplier).query(Boolean.class).single();
        if (!exists || (member.supplier() && !isContact(org, supplier, member))) throw missing();
    }

    void requireUploader(UUID org, UUID supplier, Member member) {
        supplier(org, supplier, member);
        if (!member.supplier()) throw forbidden();
    }

    void requireAdmin(Member member) {
        if (!member.admin()) throw forbidden();
    }

    private static String issuer(Jwt jwt) {
        if (jwt.getIssuer() == null) throw new DocumentFailure(UNAUTHORIZED, "IDENTITY_REQUIRED", "A verified identity is required.");
        return jwt.getIssuer().toString();
    }

    private static String subject(Jwt jwt) {
        String subject = jwt.getSubject();
        if (subject == null || subject.isBlank()) throw new DocumentFailure(UNAUTHORIZED, "IDENTITY_REQUIRED", "A verified identity is required.");
        return subject;
    }

    static DocumentFailure missing() { return new DocumentFailure(NOT_FOUND, "NOT_FOUND", "Document workspace resource not found."); }
    static DocumentFailure forbidden() { return new DocumentFailure(FORBIDDEN, "FORBIDDEN", "Your workspace role does not allow this action."); }

    record Member(UUID id, String role) {
        boolean admin() { return "ADMIN".equals(role); }
        boolean reviewer() { return "REVIEWER".equals(role); }
        boolean supplier() { return "SUPPLIER".equals(role); }
    }
}
