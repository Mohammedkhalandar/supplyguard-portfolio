package com.supplyguard.approvals;

import static com.supplyguard.approvals.ApprovalAccess.*;
import static com.supplyguard.approvals.ApprovalModels.*;

import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
class RiskService {
    private static final TypeReference<List<Factor>> FACTORS=new TypeReference<>() {};
    private final JdbcClient db;
    private final ApprovalAccess access;
    private final ApprovalPolicyService policies;
    private final EligibilityService eligibility;
    private final JsonMapper json;

    RiskService(JdbcClient db,ApprovalAccess access,ApprovalPolicyService policies,EligibilityService eligibility,JsonMapper json) {
        this.db=db;
        this.access=access;
        this.policies=policies;
        this.eligibility=eligibility;
        this.json=json;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Risk read(Jwt jwt,UUID org,UUID supplier) {
        var record=eligibility.employeeSupplier(jwt,org,supplier);
        return new Risk(current(org,record),history(org,supplier));
    }

    @Transactional(isolation=Isolation.REPEATABLE_READ)
    Assessment record(Jwt jwt,UUID org,UUID supplier,UUID key) {
        var actor=access.member(jwt,org);
        if (!actor.admin()&&!actor.procurement()) throw denied();
        var record=access.supplier(org,supplier,actor,false);
        var prior=assessments(" AND id=:key",org,supplier).param("key",key).query(this::row).optional();
        if (prior.isPresent()) return prior.get();
        var current=current(org,record);
        if (current==null) throw conflict("POLICY_REQUIRED","Publish a policy before recording an assessment.");
        int written=db.sql("""
                INSERT INTO supplier_risk_assessments(id,organization_id,supplier_id,policy_version,recorded_by,score,factors)
                VALUES(:key,:org,:supplier,:version,:actor,:score,CAST(:factors AS jsonb)) ON CONFLICT DO NOTHING
                """).param("key",key).param("org",org).param("supplier",supplier).param("version",current.policyVersion())
                .param("actor",actor.id()).param("score",current.score()).param("factors",json.writeValueAsString(current.factors())).update();
        if (written!=1) throw conflict("ASSESSMENT_RETRY","The assessment key is already in use. Reload the history.");
        access.audit(org,supplier,null,current.policyVersion(),actor.id(),"RISK_ASSESSMENT_RECORDED",null);
        return assessments(" AND id=:key",org,supplier).param("key",key).query(this::row).single();
    }

    private Assessment current(UUID org,Supplier supplier) {
        Eligibility evidence=eligibility.evaluate(org,supplier);
        if (evidence.policyVersion()==null) return null;
        Policy policy=policies.get(org,evidence.policyVersion());
        var list=evidence.evidence();
        int missing=(int)list.stream().filter(item->"MISSING".equals(item.state())).count();
        var since=evidence.evaluatedAt().minus(30,ChronoUnit.DAYS);
        int expired=(int)list.stream().filter(item->"EXPIRED".equals(item.state())&&item.expiresAt()!=null
                &&!item.expiresAt().isBefore(since)).count();
        int issues=(int)list.stream().filter(item->java.util.Set.of("REJECTED","REVOKED","CHANGES_REQUESTED").contains(item.state())).count();
        int repeated=db.sql("""
                SELECT count(*) FROM (
                  SELECT d.id FROM compliance_documents d JOIN document_versions v ON v.organization_id=d.organization_id AND v.document_id=d.id
                  JOIN document_reviews dr ON dr.organization_id=v.organization_id AND dr.version_id=v.id
                  WHERE d.organization_id=:org AND d.supplier_id=:supplier AND dr.decision='REJECTED'
                  GROUP BY d.id HAVING count(*)>=2
                ) repeated
                """).param("org",org).param("supplier",supplier.id()).query(Integer.class).single();
        var factors=List.of(
                factor(policy,RiskFactor.MISSING_EVIDENCE,missing,"Mandatory requirements with no current evidence."),
                factor(policy,RiskFactor.RECENT_EXPIRY,expired,"Current mandatory certificates that expired within the past 30 days."),
                factor(policy,RiskFactor.REPEATED_REJECTION,repeated,"Evidence records with at least two historical reviewer rejections."),
                factor(policy,RiskFactor.INACTIVE_ONBOARDING,"ACTIVE".equals(supplier.onboardingStatus())?0:1,"Inactive onboarding contributes one occurrence."),
                factor(policy,RiskFactor.OPEN_ISSUES,issues,"Current mandatory evidence that was revoked, rejected, or needs corrections."));
        int score=(int)Math.min(100,factors.stream().mapToLong(Factor::points).sum());
        return new Assessment(null,policy.version(),evidence.evaluatedAt(),score,factors);
    }

    private List<Assessment> history(UUID org,UUID supplier) {
        return assessments(" ORDER BY assessed_at DESC,id LIMIT 50",org,supplier).query(this::row).list();
    }

    private JdbcClient.StatementSpec assessments(String extra,UUID org,UUID supplier) {
        return db.sql("""
                SELECT id,policy_version,assessed_at,score,CAST(factors AS text) AS breakdown FROM supplier_risk_assessments
                WHERE organization_id=:org AND supplier_id=:supplier
                """+extra).param("org",org).param("supplier",supplier);
    }

    private Assessment row(java.sql.ResultSet rs,int row) throws java.sql.SQLException {
        return new Assessment(rs.getObject("id",UUID.class),rs.getInt("policy_version"),instant(rs,"assessed_at"),
                rs.getInt("score"),json.readValue(rs.getString("breakdown"),FACTORS));
    }

    private static Factor factor(Policy policy,RiskFactor code,int count,String explanation) {
        int weight=policy.weights().get(code);
        return new Factor(code,count,weight,(long)count*weight,explanation);
    }
}
