package com.supplyguard.approvals;

import static com.supplyguard.approvals.ApprovalAccess.*;
import static com.supplyguard.approvals.ApprovalModels.*;

import com.supplyguard.documents.DocumentQueries;
import com.supplyguard.documents.DocumentValidation;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class EligibilityService {
    private final JdbcClient db;
    private final ApprovalAccess access;
    private final ApprovalPolicyService policies;
    private final ApprovalWorkflow approvals;
    private final DocumentValidation validation;

    EligibilityService(JdbcClient db,ApprovalAccess access,ApprovalPolicyService policies,ApprovalWorkflow approvals,
                       DocumentValidation validation) {
        this.db=db;
        this.access=access;
        this.policies=policies;
        this.approvals=approvals;
        this.validation=validation;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Eligibility evaluate(Jwt jwt,UUID org,UUID id) {
        return evaluate(org,employeeSupplier(jwt,org,id));
    }

    Supplier employeeSupplier(Jwt jwt,UUID org,UUID id) {
        var actor=access.member(jwt,org);
        if (actor.supplier()) throw denied();
        return access.supplier(org,id,actor,false);
    }

    Eligibility evaluate(UUID org,Supplier supplier) {
        Instant at=db.sql("SELECT transaction_timestamp()").query(OffsetDateTime.class).single().toInstant();
        Integer version=policies.version(org);
        var evidence=evidence(org,supplier.id());
        var reasons=new ArrayList<Reason>();
        boolean suspended=db.sql("""
                SELECT EXISTS(SELECT 1 FROM supplier_suspensions WHERE organization_id=:org AND supplier_id=:supplier
                    AND reinstated_at IS NULL)
                """).param("org",org).param("supplier",supplier.id()).query(Boolean.class).single();
        if (suspended) reasons.add(reason("SUPPLIER_SUSPENDED","An active suspension blocks procurement.","Ask an administrator to review the suspension."));
        if (!"ACTIVE".equals(supplier.onboardingStatus()))
            reasons.add(reason("SUPPLIER_INACTIVE","The supplier is inactive in onboarding.","Activate the supplier before procurement."));
        String approval=approvals.latest(org,supplier.id(),version);
        if (version==null) {
            reasons.add(reason("POLICY_NOT_CONFIGURED","No approval policy has been published.","Publish an approval policy."));
        } else if (approval==null) {
            boolean historical=db.sql("""
                    SELECT EXISTS(SELECT 1 FROM supplier_approval_requests WHERE organization_id=:org
                        AND supplier_id=:supplier AND policy_version<>:version AND status='APPROVED')
                    """).param("org",org).param("supplier",supplier.id()).param("version",version).query(Boolean.class).single();
            reasons.add(historical
                    ?reason("POLICY_APPROVAL_OUTDATED","The previous approval belongs to an older policy.","Submit approval under the current policy.")
                    :reason("APPROVAL_REQUIRED","There is no active approval under the current policy.","Submit an approval request."));
        } else {
            switch (approval) {
                case "PENDING" -> reasons.add(reason("APPROVAL_PENDING","The current policy approval is awaiting a reviewer.","Complete the assigned steps."));
                case "REJECTED" -> reasons.add(reason("APPROVAL_REJECTED","The current approval request was rejected.","Resolve the review feedback and resubmit."));
                case "CHANGES_REQUESTED" -> reasons.add(reason("APPROVAL_CHANGES_REQUESTED","An approval reviewer requested changes.","Resolve the requested changes and resubmit."));
                default -> { }
            }
        }
        evidence.forEach(item->{
            Reason issue=switch(item.state()) {
                case "MISSING" -> document("MANDATORY_DOCUMENT_MISSING",item,"No current evidence is available.","Upload evidence for this requirement.");
                case "EXPIRED" -> document("MANDATORY_DOCUMENT_EXPIRED",item,"The approved certificate expired.","Submit a current version for review.");
                case "REVOKED" -> document("MANDATORY_DOCUMENT_REVOKED",item,"Approval for the current document was revoked.","Submit replacement evidence for review.");
                case "REJECTED" -> document("MANDATORY_DOCUMENT_REJECTED",item,"The current evidence was rejected.","Review the decision and upload a correction.");
                case "CHANGES_REQUESTED" -> document("POLICY_REQUIREMENT_UNSATISFIED",item,"A document reviewer requested corrections.","Address the corrections and resubmit evidence.");
                case "PENDING" -> document("MANDATORY_DOCUMENT_PENDING",item,"The latest evidence is awaiting trusted validation or approval.","Complete validation and document review.");
                default -> null;
            };
            if (issue!=null) reasons.add(issue);
        });
        boolean onlyPending=!reasons.isEmpty()&&reasons.stream().allMatch(item->
                "APPROVAL_PENDING".equals(item.code())||"MANDATORY_DOCUMENT_PENDING".equals(item.code()));
        Status status=suspended?Status.SUSPENDED:reasons.isEmpty()?Status.ELIGIBLE:onlyPending?Status.PENDING_REVIEW:Status.INELIGIBLE;
        return new Eligibility(org,supplier.id(),at,version,status,status==Status.ELIGIBLE,List.copyOf(reasons),evidence);
    }

    private List<Evidence> evidence(UUID org,UUID supplier) {
        return db.sql("""
                SELECT r.id,r.name,d.id AS document_id,v.expires_at,
                """+DocumentQueries.COVERAGE+" AS coverage "+"""
                FROM compliance_requirements r JOIN suppliers s ON s.organization_id=r.organization_id AND s.id=:supplier
                LEFT JOIN compliance_documents d ON d.organization_id=r.organization_id AND d.supplier_id=s.id AND d.requirement_id=r.id
                LEFT JOIN LATERAL (SELECT * FROM document_versions x WHERE x.organization_id=d.organization_id AND x.document_id=d.id
                    ORDER BY x.number DESC LIMIT 1) v ON true
                WHERE r.organization_id=:org AND r.enabled AND r.mandatory AND (r.country IS NULL OR r.country=s.country)
                ORDER BY lower(r.name),r.id
                """).param("supplier",supplier).param("org",org).param("development",validation.trustsDevelopmentEvidence())
                .query((rs,row)->new Evidence(rs.getObject("id",UUID.class),rs.getString("name"),
                        rs.getObject("document_id",UUID.class),rs.getString("coverage"),instant(rs,"expires_at"))).list();
    }

    private static Reason reason(String code,String explanation,String remediation) {
        return new Reason(code,null,null,explanation,remediation);
    }

    private static Reason document(String code,Evidence evidence,String explanation,String remediation) {
        return new Reason(code,evidence.requirementId(),evidence.name(),explanation,remediation);
    }
}
