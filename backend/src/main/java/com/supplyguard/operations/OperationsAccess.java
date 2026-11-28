package com.supplyguard.operations;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class OperationsAccess {
    private final JdbcClient db;
    OperationsAccess(JdbcClient db) { this.db=db; }

    List<Workspace> workspaces(Jwt jwt) {
        return identity(db.sql("""
            SELECT o.id,o.name,m.role FROM organizations o JOIN memberships m ON m.organization_id=o.id
            JOIN app_users u ON u.id=m.user_id WHERE u.oidc_issuer=:issuer AND u.oidc_subject=:subject
            ORDER BY lower(o.name),o.id
            """),jwt).query((r,n)->new Workspace(r.getObject("id",UUID.class),r.getString("name"),r.getString("role"))).list();
    }

    Member member(Jwt jwt,UUID org) {
        return identity(db.sql("""
            SELECT m.user_id,m.role FROM memberships m JOIN app_users u ON u.id=m.user_id
            WHERE m.organization_id=:org AND u.oidc_issuer=:issuer AND u.oidc_subject=:subject
            """).param("org",org),jwt).query((r,n)->new Member(r.getObject("user_id",UUID.class),r.getString("role")))
            .optional().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Workspace not found."));
    }

    Member employee(Jwt jwt,UUID org) {
        Member member=member(jwt,org);
        if ("SUPPLIER".equals(member.role())) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Analytics require a workspace employee.");
        return member;
    }

    private static JdbcClient.StatementSpec identity(JdbcClient.StatementSpec query,Jwt jwt) {
        if (jwt.getIssuer()==null||jwt.getSubject()==null||jwt.getSubject().isBlank())
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Verified identity required.");
        return query.param("issuer",jwt.getIssuer().toString()).param("subject",jwt.getSubject());
    }
    record Member(UUID id,String role) {}
    record Workspace(UUID id,String name,String role) {}
}
