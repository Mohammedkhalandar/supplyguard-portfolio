package com.supplyguard.documents;

import static com.supplyguard.documents.DocumentModels.*;
import static org.springframework.http.HttpStatus.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class RequirementService {
    private static final String SELECT = """
            SELECT r.id, d.code, r.name, r.description, r.country, r.mandatory, r.enabled,
                   r.validity_days, r.reviewer_id, r.version
            FROM compliance_requirements r JOIN document_definitions d
              ON d.organization_id = r.organization_id AND d.id = r.definition_id
            WHERE r.organization_id = :org
            """;
    private final JdbcClient db;
    private final DocumentAccess access;

    RequirementService(JdbcClient db, DocumentAccess access) {
        this.db = db;
        this.access = access;
    }

    List<Requirement> list(Jwt jwt, UUID org) {
        var member = access.member(jwt, org);
        return db.sql(SELECT + (member.supplier() ? """
                AND r.enabled AND EXISTS (
                  SELECT 1 FROM supplier_contacts c JOIN suppliers s ON s.organization_id = c.organization_id AND s.id = c.supplier_id
                  WHERE c.organization_id = :org AND c.user_id = :user AND (r.country IS NULL OR r.country = s.country))
                """ : "") + " ORDER BY lower(r.name), r.id")
                .param("org", org).param("user", member.id()).query(RequirementService::map).list();
    }

    List<Reviewer> reviewers(Jwt jwt, UUID org) {
        access.requireAdmin(access.member(jwt, org));
        return db.sql("""
                SELECT u.id, u.oidc_subject FROM memberships m JOIN app_users u ON u.id = m.user_id
                WHERE m.organization_id = :org AND m.role = 'REVIEWER' ORDER BY u.oidc_subject
                """).param("org", org).query((rs, row) -> new Reviewer(rs.getObject("id", UUID.class), rs.getString("oidc_subject"))).list();
    }

    @Transactional
    Requirement save(Jwt jwt, UUID org, UUID id, RequirementInput input) {
        var actor = access.member(jwt, org);
        access.requireAdmin(actor);
        boolean assigned = db.sql("""
                SELECT EXISTS(SELECT 1 FROM memberships WHERE organization_id = :org AND user_id = :reviewer AND role = 'REVIEWER')
                """).param("org", org).param("reviewer", input.reviewerId()).query(Boolean.class).single();
        if (!assigned) throw new DocumentFailure(BAD_REQUEST, "INVALID_REVIEWER", "Choose a reviewer from this workspace.");
        UUID result;
        if (id == null) {
            UUID definition;
            try {
                definition = db.sql("""
                        INSERT INTO document_definitions(organization_id, code) VALUES (:org, :code) RETURNING id
                        """).param("org", org).param("code", input.code()).query(UUID.class).single();
            } catch (DuplicateKeyException exception) {
                throw new DocumentFailure(CONFLICT, "DUPLICATE_REQUIREMENT", "This requirement code already exists.");
            }
            result = bind(db.sql("""
                    INSERT INTO compliance_requirements(organization_id, definition_id, name, description, country,
                        mandatory, enabled, validity_days, reviewer_id)
                    VALUES (:org, :definition, :name, :description, :country, :mandatory, :enabled, :days, :reviewer) RETURNING id
                    """).param("definition", definition), org, input).query(UUID.class).single();
        } else {
            Requirement before = find(org, id);
            if (!before.code().equals(input.code())) {
                throw new DocumentFailure(BAD_REQUEST, "IMMUTABLE_CODE", "The document definition code cannot be changed.");
            }
            if (input.version() == null) throw new DocumentFailure(BAD_REQUEST, "VERSION_REQUIRED", "Send the latest requirement version.");
            int updated = bind(db.sql("""
                    UPDATE compliance_requirements SET name = :name, description = :description, country = :country,
                        mandatory = :mandatory, enabled = :enabled, validity_days = :days, reviewer_id = :reviewer, version = version + 1
                    WHERE organization_id = :org AND id = :id AND version = :version
                    """).param("id", id).param("version", input.version()), org, input).update();
            if (updated != 1) throw new DocumentFailure(CONFLICT, "STALE_REQUIREMENT", "Reload the requirement before editing it.");
            result = id;
        }
        db.sql("""
                INSERT INTO document_audit_events(organization_id, requirement_id, actor_id, action)
                VALUES (:org, :id, :actor, :action)
                """).param("org", org).param("id", result).param("actor", actor.id())
                .param("action", id == null ? "REQUIREMENT_CREATED" : "REQUIREMENT_UPDATED").update();
        return find(org, result);
    }

    Requirement find(UUID org, UUID id) {
        return db.sql(SELECT + " AND r.id = :id").param("org", org).param("id", id)
                .query(RequirementService::map).optional().orElseThrow(DocumentAccess::missing);
    }

    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec sql, UUID org, RequirementInput input) {
        return sql.param("org", org).param("name", input.name().strip()).param("description", input.description().strip())
                .param("country", input.country()).param("mandatory", input.mandatory()).param("enabled", input.enabled())
                .param("days", input.validityDays()).param("reviewer", input.reviewerId());
    }

    private static Requirement map(ResultSet rs, int row) throws SQLException {
        return new Requirement(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("description"), rs.getString("country"), rs.getBoolean("mandatory"), rs.getBoolean("enabled"),
                rs.getObject("validity_days", Integer.class), rs.getObject("reviewer_id", UUID.class), rs.getInt("version"));
    }
}
