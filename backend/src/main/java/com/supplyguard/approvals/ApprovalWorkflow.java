package com.supplyguard.approvals;

import static com.supplyguard.approvals.ApprovalAccess.*;
import static com.supplyguard.approvals.ApprovalModels.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
class ApprovalWorkflow {
    private static final String REQUESTS = """
            SELECT a.*,s.name AS supplier_name FROM supplier_approval_requests a
            JOIN suppliers s ON s.organization_id=a.organization_id AND s.id=a.supplier_id
            WHERE a.organization_id=:org
            """;
    private static final String NEXT = """
            SELECT st.id,st.step_number,st.reviewer_id FROM supplier_approval_steps st
            WHERE st.organization_id=:org AND st.request_id=:request AND NOT EXISTS(
                SELECT 1 FROM supplier_approval_decisions d WHERE d.organization_id=st.organization_id AND d.step_id=st.id)
            ORDER BY st.step_number LIMIT 1
            """;
    private final JdbcClient db;
    private final ApprovalAccess access;
    private final ApprovalPolicyService policies;

    ApprovalWorkflow(JdbcClient db,ApprovalAccess access,ApprovalPolicyService policies) {
        this.db=db;
        this.access=access;
        this.policies=policies;
    }

    @Transactional
    Request start(Jwt jwt,UUID org,UUID supplier,UUID key) {
        var actor=access.member(jwt,org);
        if (!(actor.admin()||actor.procurement()||actor.supplier())) throw denied();
        Policy policy=policies.lockCurrent(org);
        var record=access.supplier(org,supplier,actor,true);
        var replay=db.sql(REQUESTS+" AND a.supplier_id=:supplier AND a.id=:id AND a.submitted_by=:actor")
                .param("org",org).param("supplier",supplier).param("id",key).param("actor",actor.id())
                .query(ApprovalWorkflow::header).optional();
        if (replay.isPresent()) return view(org,replay.get(),actor,policy.version());
        if (!"ACTIVE".equals(record.onboardingStatus())) throw conflict("SUPPLIER_INACTIVE","Activate this supplier before submitting approval.");
        var previous=latest(org,supplier,policy.version());
        if ("PENDING".equals(previous)||"APPROVED".equals(previous))
            throw conflict("REQUEST_EXISTS","A current pending or approved request already exists.");
        int written=db.sql("""
                INSERT INTO supplier_approval_requests(id,organization_id,supplier_id,policy_version,submitted_by,status)
                VALUES(:id,:org,:supplier,:version,:actor,'PENDING') ON CONFLICT DO NOTHING
                """).param("id",key).param("org",org).param("supplier",supplier).param("version",policy.version())
                .param("actor",actor.id()).update();
        if (written!=1) throw conflict("REQUEST_KEY_CONFLICT","The request key is already in use.");
        UUID id=key;
        for (int step=1;step<=policy.steps();step++) {
            db.sql("INSERT INTO supplier_approval_steps(organization_id,request_id,step_number) VALUES(:org,:id,:step)")
                    .param("org",org).param("id",id).param("step",step).update();
        }
        access.audit(org,supplier,id,policy.version(),actor.id(),previous==null?"REQUEST_SUBMITTED":"REQUEST_RESUBMITTED",null);
        return view(org,load(org,id,false),actor,policy.version());
    }

    @Transactional
    Request assign(Jwt jwt,UUID org,UUID id,int step,Assign input) {
        var actor=access.member(jwt,org);
        if (!actor.admin()) throw denied();
        Policy policy=policies.lockCurrent(org);
        Header request=load(org,id,true);
        requireCurrent(request,policy.version(),input.revision());
        access.requireReviewer(org,input.reviewerId());
        requireIndependent(org,policy,request,input.reviewerId());
        var steps=steps(org,id);
        Step target=steps.stream().filter(item->item.number()==step).findFirst().orElseThrow(ApprovalAccess::missing);
        if (target.decision()!=null) throw conflict("STEP_ALREADY_DECIDED","A completed step cannot be reassigned.");
        if (steps.stream().anyMatch(item->item.number()!=step&&input.reviewerId().equals(item.reviewerId())))
            throw conflict("DISTINCT_REVIEWERS_REQUIRED","Sequential steps require different reviewers.");
        if (Objects.equals(target.reviewerId(),input.reviewerId()))
            throw conflict("ASSIGNMENT_EXISTS","This reviewer is already assigned to the step.");
        db.sql("""
                UPDATE supplier_approval_steps SET reviewer_id=:reviewer WHERE organization_id=:org AND request_id=:id AND step_number=:step
                """).param("org",org).param("id",id).param("step",step).param("reviewer",input.reviewerId()).update();
        update(org,id,"PENDING");
        access.audit(org,request.supplier(),id,policy.version(),actor.id(),"REVIEWER_ASSIGNED",
                "Step "+step+": "+input.reviewerId());
        return view(org,load(org,id,false),actor,policy.version());
    }

    @Transactional
    Request decide(Jwt jwt,UUID org,UUID id,int step,DecisionInput input) {
        var actor=access.member(jwt,org);
        if (!actor.reviewer()) throw denied();
        access.requireReviewer(org,actor.id());
        Policy policy=policies.lockCurrent(org);
        Header request=load(org,id,true);
        requireCurrent(request,policy.version(),input.revision());
        var next=db.sql(NEXT).param("org",org).param("request",id)
                .query((rs,row)->new Assignment(rs.getObject("id",UUID.class),rs.getInt("step_number"),
                        rs.getObject("reviewer_id",UUID.class))).optional()
                .orElseThrow(()->conflict("REQUEST_RESOLVED","The request no longer has a pending step."));
        if (next.number()!=step) throw conflict("STEP_NOT_READY","Only the current approval step may be decided.");
        if (!actor.id().equals(next.reviewer())) throw denied();
        requireIndependent(org,policy,request,actor.id());
        db.sql("""
                INSERT INTO supplier_approval_decisions(organization_id,step_id,actor_id,decision,reason)
                VALUES(:org,:step,:actor,:decision,:reason)
                """).param("org",org).param("step",next.id()).param("actor",actor.id())
                .param("decision",input.decision().name()).param("reason",input.reason().strip()).update();
        String nextStatus=input.decision()==Decision.APPROVED&&step<policy.steps()?"PENDING":input.decision().name();
        update(org,id,nextStatus);
        access.audit(org,request.supplier(),id,policy.version(),actor.id(),"STEP_"+input.decision().name(),input.reason().strip());
        return view(org,load(org,id,false),actor,policy.version());
    }

    @Transactional
    Suspension suspension(Jwt jwt,UUID org,UUID supplier,UUID id,String reason,boolean reinstate) {
        var actor=access.member(jwt,org);
        if (!actor.admin()) throw denied();
        access.supplier(org,supplier,actor,true);
        var target=db.sql("SELECT * FROM supplier_suspensions WHERE organization_id=:org AND supplier_id=:supplier AND id=:id")
                .param("org",org).param("supplier",supplier).param("id",id).query(ApprovalWorkflow::suspensionRow).optional();
        if (target.isPresent() && (!reinstate || target.get().reinstatedAt()!=null)) return target.get();
        var active=db.sql("""
                SELECT id FROM supplier_suspensions WHERE organization_id=:org AND supplier_id=:supplier AND reinstated_at IS NULL
                """).param("org",org).param("supplier",supplier).query(UUID.class).optional();
        if (reinstate) {
            if (active.filter(id::equals).isEmpty()) throw conflict("STALE_SUSPENSION","Reload the active suspension before reinstating.");
            db.sql("""
                    UPDATE supplier_suspensions SET reinstated_by=:actor,reinstated_at=statement_timestamp(),
                        reinstatement_reason=:reason WHERE organization_id=:org AND id=:id
                    """).param("org",org).param("id",id).param("actor",actor.id()).param("reason",reason.strip()).update();
        } else {
            if (active.isPresent()) throw conflict("ALREADY_SUSPENDED","An active suspension is already recorded.");
            int written=db.sql("""
                    INSERT INTO supplier_suspensions(id,organization_id,supplier_id,suspended_by,reason)
                    VALUES(:id,:org,:supplier,:actor,:reason) ON CONFLICT DO NOTHING
                    """).param("org",org).param("supplier",supplier).param("actor",actor.id())
                    .param("id",id).param("reason",reason.strip()).update();
            if (written!=1) throw conflict("SUSPENSION_KEY_CONFLICT","The suspension key is already in use.");
        }
        access.audit(org,supplier,null,null,actor.id(),reinstate?"SUPPLIER_REINSTATED":"SUPPLIER_SUSPENDED",reason.strip());
        return db.sql("SELECT * FROM supplier_suspensions WHERE organization_id=:org AND id=:id")
                .param("org",org).param("id",id).query(ApprovalWorkflow::suspensionRow).single();
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    List<Request> queue(Jwt jwt,UUID org,int page,int size) {
        var actor=access.member(jwt,org);
        if (actor.supplier()) throw denied();
        Integer active=policies.version(org);
        if (active==null) return List.of();
        return db.sql(REQUESTS+"""
                AND a.status='PENDING' AND a.policy_version=:policy
                AND (NOT :reviewer OR :actor=(SELECT st.reviewer_id FROM supplier_approval_steps st
                  WHERE st.organization_id=a.organization_id AND st.request_id=a.id AND NOT EXISTS(
                    SELECT 1 FROM supplier_approval_decisions d WHERE d.organization_id=st.organization_id AND d.step_id=st.id)
                  ORDER BY st.step_number LIMIT 1))
                ORDER BY a.submitted_at,a.id LIMIT :size OFFSET :offset
                """).param("org",org).param("policy",active).param("reviewer",actor.reviewer()).param("actor",actor.id())
                .param("size",size).param("offset",(long)page*size).query(ApprovalWorkflow::header).list()
                .stream().map(row->view(org,row,actor,active)).toList();
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    Journey journey(Jwt jwt,UUID org,UUID supplier) {
        var actor=access.member(jwt,org);
        access.supplier(org,supplier,actor,false);
        Integer active=policies.version(org);
        var requests=db.sql(REQUESTS+" AND a.supplier_id=:supplier ORDER BY a.submitted_at DESC,a.id")
                .param("org",org).param("supplier",supplier).query(ApprovalWorkflow::header).list()
                .stream().map(row->view(org,row,actor,active)).toList();
        var suspensions=db.sql("""
                SELECT * FROM supplier_suspensions WHERE organization_id=:org AND supplier_id=:supplier ORDER BY suspended_at DESC,id
                """).param("org",org).param("supplier",supplier).query(ApprovalWorkflow::suspensionRow).list();
        var audit=db.sql("""
                SELECT id,request_id,actor_id,action,detail,occurred_at FROM supplier_approval_audit_events
                WHERE organization_id=:org AND supplier_id=:supplier ORDER BY occurred_at DESC,id
                """).param("org",org).param("supplier",supplier)
                .query((rs,row)->new Audit(rs.getObject("id",UUID.class),rs.getObject("request_id",UUID.class),
                        rs.getObject("actor_id",UUID.class),rs.getString("action"),rs.getString("detail"),instant(rs,"occurred_at"))).list();
        return new Journey(active,requests,suspensions,audit);
    }

    String latest(UUID org,UUID supplier,Integer version) {
        if (version==null) return null;
        return db.sql("""
                SELECT status FROM supplier_approval_requests WHERE organization_id=:org AND supplier_id=:supplier AND policy_version=:version
                ORDER BY submitted_at DESC,id DESC LIMIT 1
                """).param("org",org).param("supplier",supplier).param("version",version).query(String.class).optional().orElse(null);
    }

    private void requireIndependent(UUID org,Policy policy,Header request,UUID reviewer) {
        if (policy.separationOfDuties()&&(request.submitter().equals(reviewer)||access.linkedContact(org,request.supplier(),reviewer)))
            throw new Failure(HttpStatus.FORBIDDEN,"SELF_APPROVAL","Separation of duties forbids this reviewer.");
    }

    private static void requireCurrent(Header request,int policy,int revision) {
        if (request.policy()!=policy) throw conflict("POLICY_SUPERSEDED","Submit a new request under the current policy.");
        if (request.revision()!=revision) throw conflict("STALE_REQUEST","The approval changed. Reload the request before continuing.");
        if (!"PENDING".equals(request.status())) throw conflict("REQUEST_RESOLVED","The approval request is already resolved.");
    }

    private void update(UUID org,UUID id,String status) {
        db.sql("""
                UPDATE supplier_approval_requests
                SET revision=revision+1,status=:status,resolved_at=CASE WHEN :status='PENDING' THEN NULL ELSE statement_timestamp() END
                WHERE organization_id=:org AND id=:id
                """).param("org",org).param("id",id).param("status",status).update();
    }

    private Header load(UUID org,UUID id,boolean lock) {
        return db.sql(REQUESTS+" AND a.id=:id"+(lock?" FOR UPDATE OF a":"")).param("org",org).param("id",id)
                .query(ApprovalWorkflow::header).optional().orElseThrow(ApprovalAccess::missing);
    }

    private List<Step> steps(UUID org,UUID request) {
        return db.sql("""
                SELECT st.step_number,st.reviewer_id,d.decision,d.reason,d.actor_id,d.decided_at
                FROM supplier_approval_steps st LEFT JOIN supplier_approval_decisions d
                  ON d.organization_id=st.organization_id AND d.step_id=st.id
                WHERE st.organization_id=:org AND st.request_id=:id ORDER BY st.step_number
                """).param("org",org).param("id",request)
                .query((rs,row)->new Step(rs.getInt("step_number"),rs.getObject("reviewer_id",UUID.class),
                        rs.getString("decision"),rs.getString("reason"),rs.getObject("actor_id",UUID.class),instant(rs,"decided_at"))).list();
    }

    private Request view(UUID org,Header request,Member actor,Integer active) {
        List<Step> steps=steps(org,request.id());
        boolean current=Objects.equals(active,request.policy());
        String status=!current&&"PENDING".equals(request.status())?"SUPERSEDED":request.status();
        boolean canDecide=actor.reviewer()&&current&&"PENDING".equals(status)&&steps.stream()
                .filter(step->step.decision()==null).findFirst().map(step->actor.id().equals(step.reviewerId())).orElse(false);
        return new Request(request.id(),request.supplier(),request.supplierName(),request.policy(),request.revision(),
                status,request.submitter(),request.submitted(),request.resolved(),steps,canDecide);
    }

    private static Header header(ResultSet rs,int row) throws SQLException {
        return new Header(rs.getObject("id",UUID.class),rs.getObject("supplier_id",UUID.class),rs.getString("supplier_name"),
                rs.getInt("policy_version"),rs.getInt("revision"),rs.getString("status"),rs.getObject("submitted_by",UUID.class),
                instant(rs,"submitted_at"),instant(rs,"resolved_at"));
    }

    private static Suspension suspensionRow(ResultSet rs,int row) throws SQLException {
        return new Suspension(rs.getObject("id",UUID.class),instant(rs,"suspended_at"),rs.getString("reason"),
                instant(rs,"reinstated_at"),rs.getString("reinstatement_reason"));
    }

    private record Header(UUID id,UUID supplier,String supplierName,int policy,int revision,String status,UUID submitter,
                          Instant submitted,Instant resolved) {}
    private record Assignment(UUID id,int number,UUID reviewer) {}
}
