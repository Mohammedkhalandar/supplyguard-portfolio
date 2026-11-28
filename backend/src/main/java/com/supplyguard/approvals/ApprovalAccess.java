package com.supplyguard.approvals;

import static org.springframework.http.HttpStatus.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
class ApprovalAccess {
    final JdbcClient db;
    ApprovalAccess(JdbcClient db) { this.db = db; }

    List<ApprovalModels.Workspace> workspaces(Jwt jwt) {
        return identity(db.sql("""
                SELECT o.id, o.name, m.role FROM app_users u JOIN memberships m ON u.id=m.user_id
                JOIN organizations o ON o.id=m.organization_id
                WHERE u.oidc_issuer=:issuer AND u.oidc_subject=:subject ORDER BY lower(o.name),o.id
                """),jwt).query((rs,row)->new ApprovalModels.Workspace(rs.getObject("id",UUID.class),
                        rs.getString("name"),rs.getString("role"))).list();
    }

    Member member(Jwt jwt, UUID org) {
        return identity(db.sql("""
                SELECT u.id,m.role FROM app_users u JOIN memberships m ON u.id=m.user_id
                WHERE m.organization_id=:org AND u.oidc_issuer=:issuer AND u.oidc_subject=:subject
                """).param("org",org),jwt).query((rs,row)->new Member(rs.getObject("id",UUID.class),rs.getString("role")))
                .optional().orElseThrow(ApprovalAccess::missing);
    }

    List<ApprovalModels.Supplier> suppliers(UUID org, Member member) {
        return db.sql("""
                SELECT s.id,s.name,s.status FROM suppliers s WHERE s.organization_id=:org
                AND (NOT :external OR EXISTS(SELECT 1 FROM supplier_contacts c
                   WHERE c.organization_id=s.organization_id AND c.supplier_id=s.id AND c.user_id=:actor))
                ORDER BY lower(s.name),s.id
                """).param("org",org).param("external",member.supplier()).param("actor",member.id())
                .query(ApprovalAccess::supplierRow).list();
    }

    ApprovalModels.Supplier supplier(UUID org, UUID id, Member member, boolean lock) {
        return db.sql("""
                SELECT s.id,s.name,s.status FROM suppliers s WHERE s.organization_id=:org AND s.id=:id
                AND (NOT :external OR EXISTS(SELECT 1 FROM supplier_contacts c
                   WHERE c.organization_id=s.organization_id AND c.supplier_id=s.id AND c.user_id=:actor))
                """+(lock?" FOR UPDATE OF s":"")).param("org",org).param("id",id)
                .param("external",member.supplier()).param("actor",member.id())
                .query(ApprovalAccess::supplierRow).optional().orElseThrow(ApprovalAccess::missing);
    }

    List<ApprovalModels.Reviewer> reviewers(UUID org) {
        return db.sql("""
                SELECT u.id,u.oidc_subject FROM memberships m JOIN app_users u ON m.user_id=u.id
                WHERE m.organization_id=:org AND m.role='REVIEWER' ORDER BY u.oidc_subject
                """).param("org",org).query((rs,row)->new ApprovalModels.Reviewer(rs.getObject("id",UUID.class),
                        rs.getString("oidc_subject"))).list();
    }

    void requireReviewer(UUID org, UUID user) {
        var membership=db.sql("""
                SELECT role FROM memberships WHERE organization_id=:org AND user_id=:user FOR SHARE
                """).param("org",org).param("user",user).query(String.class).optional();
        if (membership.filter("REVIEWER"::equals).isEmpty()) throw denied();
    }

    boolean linkedContact(UUID org, UUID supplier, UUID user) {
        return db.sql("""
                SELECT EXISTS(SELECT 1 FROM supplier_contacts WHERE organization_id=:org AND supplier_id=:id AND user_id=:user)
                """).param("org",org).param("id",supplier).param("user",user).query(Boolean.class).single();
    }

    void audit(UUID org, UUID supplier, UUID request, Integer policy, UUID actor, String action, String detail) {
        db.sql("""
                INSERT INTO supplier_approval_audit_events(organization_id,supplier_id,request_id,policy_version,actor_id,action,detail)
                VALUES(:org,:supplier,:request,:policy,:actor,:action,:detail)
                """).param("org",org).param("supplier",supplier).param("request",request).param("policy",policy)
                .param("actor",actor).param("action",action).param("detail",detail).update();
    }

    private static JdbcClient.StatementSpec identity(JdbcClient.StatementSpec sql, Jwt jwt) {
        if (jwt.getIssuer()==null || jwt.getSubject()==null || jwt.getSubject().isBlank())
            throw new Failure(UNAUTHORIZED,"IDENTITY_REQUIRED","A verified identity is required.");
        return sql.param("issuer",jwt.getIssuer().toString()).param("subject",jwt.getSubject());
    }

    private static ApprovalModels.Supplier supplierRow(ResultSet rs,int row) throws SQLException {
        return new ApprovalModels.Supplier(rs.getObject("id",UUID.class),rs.getString("name"),rs.getString("status"));
    }

    static Instant instant(ResultSet rs,String field) throws SQLException {
        OffsetDateTime value=rs.getObject(field,OffsetDateTime.class);
        return value==null?null:value.toInstant();
    }

    static Failure missing() { return new Failure(NOT_FOUND,"NOT_FOUND","Approval workspace resource not found."); }
    static Failure denied() { return new Failure(FORBIDDEN,"FORBIDDEN","Your role or assignment does not allow this action."); }
    static Failure conflict(String code,String detail) { return new Failure(CONFLICT,code,detail); }

    record Member(UUID id,String role) {
        boolean admin() { return "ADMIN".equals(role); }
        boolean supplier() { return "SUPPLIER".equals(role); }
        boolean reviewer() { return "REVIEWER".equals(role); }
        boolean procurement() { return "PROCUREMENT".equals(role); }
    }
    static final class Failure extends RuntimeException {
        final HttpStatus status;
        final String code;
        Failure(HttpStatus status,String code,String message) { super(message); this.status=status; this.code=code; }
    }
}
