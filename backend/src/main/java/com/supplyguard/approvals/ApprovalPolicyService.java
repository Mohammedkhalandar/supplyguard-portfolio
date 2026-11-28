package com.supplyguard.approvals;

import static com.supplyguard.approvals.ApprovalAccess.*;
import static com.supplyguard.approvals.ApprovalModels.*;

import java.util.EnumMap;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Isolation;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ApprovalPolicyService {
    private final JdbcClient db;
    private final ApprovalAccess access;
    ApprovalPolicyService(JdbcClient db,ApprovalAccess access) { this.db=db; this.access=access; }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    java.util.List<Policy> history(Jwt jwt,UUID org) {
        if (access.member(jwt,org).supplier()) throw denied();
        return db.sql("SELECT version FROM approval_policy_versions WHERE organization_id=:org ORDER BY version DESC")
                .param("org",org).query(Integer.class).list().stream().map(version->get(org,version)).toList();
    }

    @Transactional
    Policy publish(Jwt jwt,UUID org,PolicyInput input) {
        var actor=access.member(jwt,org);
        if (!actor.admin()) throw denied();
        if (!input.weights().keySet().equals(java.util.EnumSet.allOf(RiskFactor.class)))
            throw new Failure(HttpStatus.BAD_REQUEST,"RISK_WEIGHTS_REQUIRED","Set all five risk weights.");
        db.sql("INSERT INTO approval_policies(organization_id) VALUES(:org) ON CONFLICT DO NOTHING").param("org",org).update();
        lock(org,true);
        Integer latest=version(org);
        int current=latest==null?0:latest;
        if (current!=input.expectedVersion()) throw conflict("STALE_POLICY","Reload the latest policy before publishing.");
        int next=current+1;
        db.sql("""
                INSERT INTO approval_policy_versions(organization_id,version,name,step_count,separation_of_duties,published_by)
                VALUES(:org,:version,:name,:steps,:separation,:actor)
                """).param("org",org).param("version",next).param("name",input.name().strip()).param("steps",input.steps())
                .param("separation",input.separationOfDuties()).param("actor",actor.id()).update();
        input.weights().forEach((factor,weight)->db.sql("""
                INSERT INTO approval_risk_rules(organization_id,policy_version,factor,weight)
                VALUES(:org,:version,:factor,:weight)
                """).param("org",org).param("version",next).param("factor",factor.name()).param("weight",weight).update());
        access.audit(org,null,null,next,actor.id(),"POLICY_PUBLISHED",input.name().strip());
        return get(org,next);
    }

    Policy lockCurrent(UUID org) {
        lock(org,false);
        Integer version=version(org);
        if (version==null) throw conflict("POLICY_REQUIRED","Publish an approval policy before starting a request.");
        return get(org,version);
    }

    Integer version(UUID org) {
        return db.sql("SELECT max(version) FROM approval_policy_versions WHERE organization_id=:org")
                .param("org",org).query(Integer.class).optional().orElse(null);
    }

    Policy get(UUID org,int version) {
        Map<RiskFactor,Integer> weights=new EnumMap<>(RiskFactor.class);
        db.sql("""
                SELECT factor,weight FROM approval_risk_rules WHERE organization_id=:org AND policy_version=:version ORDER BY factor
                """).param("org",org).param("version",version)
                .query((rs,row)->Map.entry(RiskFactor.valueOf(rs.getString("factor")),rs.getInt("weight"))).list()
                .forEach(entry->weights.put(entry.getKey(),entry.getValue()));
        return db.sql("""
                SELECT name,step_count,separation_of_duties,published_at FROM approval_policy_versions
                WHERE organization_id=:org AND version=:version
                """).param("org",org).param("version",version).query((rs,row)->new Policy(version,rs.getString("name"),
                        rs.getInt("step_count"),rs.getBoolean("separation_of_duties"),instant(rs,"published_at"),Map.copyOf(weights)))
                .optional().orElseThrow(ApprovalAccess::missing);
    }

    private void lock(UUID org,boolean write) {
        db.sql("SELECT organization_id FROM approval_policies WHERE organization_id=:org"+(write?" FOR UPDATE":" FOR SHARE"))
                .param("org",org).query(UUID.class).optional();
    }
}
