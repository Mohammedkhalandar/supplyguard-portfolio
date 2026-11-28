package com.supplyguard.approvals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties="server.address=127.0.0.1")
@EnabledIfEnvironmentVariable(named="SUPPLYGUARD_TEST_DB_URL",matches=".+")
class ApprovalPostgresTest {
    private static final String ISSUER="http://localhost:8081/realms/supplyguard";
    private static final JsonMapper JSON=JsonMapper.builder().build();
    private final UUID org=UUID.randomUUID();
    private final UUID foreignOrg=UUID.randomUUID();
    private final UUID supplier=UUID.randomUUID();
    private final HttpClient http=HttpClient.newHttpClient();
    private final String admin=UUID.randomUUID().toString();
    private final String supplierUser=UUID.randomUUID().toString();
    private final String procurement=UUID.randomUUID().toString();
    private final String first=UUID.randomUUID().toString();
    private final String second=UUID.randomUUID().toString();
    private final String outsider=UUID.randomUUID().toString();
    @LocalServerPort private int port;
    @Autowired private JdbcClient db;
    @MockitoBean private JwtDecoder decoder;
    private UUID requirement;
    private UUID firstReviewer;
    private UUID secondReviewer;
    private UUID contact;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",()->System.getenv("SUPPLYGUARD_TEST_DB_URL"));
    }

    @BeforeEach
    void setup() {
        when(decoder.decode(anyString())).thenAnswer(call->Jwt.withTokenValue(call.getArgument(0))
                .header("alg","RS256").issuer(ISSUER).subject(call.getArgument(0)).build());
        db.sql("INSERT INTO organizations(id,name) VALUES(:org,'Approval QA'),(:foreign,'External QA')")
                .param("org",org).param("foreign",foreignOrg).update();
        member(org,admin,"ADMIN");
        member(org,procurement,"PROCUREMENT");
        contact=member(org,supplierUser,"SUPPLIER");
        firstReviewer=member(org,first,"REVIEWER");
        secondReviewer=member(org,second,"REVIEWER");
        member(foreignOrg,outsider,"ADMIN");
        db.sql("""
                INSERT INTO suppliers(id,organization_id,name,contact_email,country,status)
                VALUES(:id,:org,'Fixture supplier','qa@example.test','GB','ACTIVE')
                """).param("id",supplier).param("org",org).update();
        link(contact);
        UUID definition=db.sql("INSERT INTO document_definitions(organization_id,code) VALUES(:org,'INSURANCE') RETURNING id")
                .param("org",org).query(UUID.class).single();
        requirement=db.sql("""
                INSERT INTO compliance_requirements(organization_id,definition_id,name,description,country,mandatory,enabled,reviewer_id)
                VALUES(:org,:def,'Insurance','Test requirement','GB',true,true,:reviewer) RETURNING id
                """).param("org",org).param("def",definition).param("reviewer",firstReviewer).query(UUID.class).single();
    }

    @Test
    void currentApprovalAndValidEvidenceAreEligible() throws Exception {
        approve();
        evidence("APPROVED","CLEAN","transaction_timestamp()+interval '1 day'");
        var result=eligibility("ELIGIBLE");
        assertThat(result.get("eligible").asBoolean()).isTrue();
        assertThat(result.get("policyVersion").asInt()).isEqualTo(1);
        assertThat(result.get("organizationId").asText()).isEqualTo(org.toString());
        assertThat(result.get("supplierId").asText()).isEqualTo(supplier.toString());
        assertThat(Instant.parse(result.get("evaluatedAt").asText())).isNotNull();
    }

    @Test
    void expiredAndRevokedEvidenceAreIndependentBlockingReasons() throws Exception {
        approve();
        evidence("APPROVED","CLEAN","transaction_timestamp()-interval '1 second'");
        expectReason("INELIGIBLE","MANDATORY_DOCUMENT_EXPIRED");
        evidence("REVOKED","CLEAN","NULL");
        expectReason("INELIGIBLE","MANDATORY_DOCUMENT_REVOKED");
    }

    @Test
    void suspensionOverridesApprovalAndReinstatementReevaluates() throws Exception {
        approve();
        evidence("APPROVED","CLEAN","NULL");
        var key=UUID.randomUUID();
        check(200,admin,base()+"/suspend","POST",Map.of("reason","Suspension test","idempotencyKey",key));
        expectReason("SUSPENDED","SUPPLIER_SUSPENDED");
        check(409,admin,base()+"/suspend","POST",Map.of("reason","Another suspension","idempotencyKey",UUID.randomUUID()));
        check(200,admin,base()+"/reinstate","POST",Map.of("reason","Issue cleared","suspensionId",key));
        eligibility("ELIGIBLE");
        check(200,admin,base()+"/reinstate","POST",Map.of("reason","Replay","suspensionId",key));
        check(200,admin,base()+"/suspend","POST",Map.of("reason","Replay","idempotencyKey",key));
        eligibility("ELIGIBLE");
        var next=UUID.randomUUID();
        check(200,admin,base()+"/suspend","POST",Map.of("reason","New suspension","idempotencyKey",next));
        check(200,admin,base()+"/reinstate","POST",Map.of("reason","Replay","suspensionId",key));
        expectReason("SUSPENDED","SUPPLIER_SUSPENDED");
    }

    @Test
    void missingEvidenceBlocksAnApprovedSupplier() throws Exception {
        approve();
        expectReason("INELIGIBLE","MANDATORY_DOCUMENT_MISSING");
    }

    @Test
    void unreviewedRevisionAndDevelopmentEvidenceCannotInheritTrust() throws Exception {
        approve();
        evidence("APPROVED","CLEAN","NULL");
        evidence("PENDING_REVIEW","CLEAN","NULL");
        expectReason("PENDING_REVIEW","MANDATORY_DOCUMENT_PENDING");
        evidence("APPROVED","DEVELOPMENT_ONLY","NULL");
        expectReason("PENDING_REVIEW","MANDATORY_DOCUMENT_PENDING");
    }

    @Test
    void newPolicyAndChangedRequirementsReevaluateImmediately() throws Exception {
        approve();
        evidence("APPROVED","CLEAN","NULL");
        eligibility("ELIGIBLE");
        publish(2,1,30);
        expectReason("INELIGIBLE","POLICY_APPROVAL_OUTDATED");
        var request=start();
        var assigned=assign(request,1,firstReviewer);
        assigned=assign(assigned,2,secondReviewer);
        var approved=decide(200,first,assigned,1,"APPROVED");
        decide(200,second,approved,2,"APPROVED");
        eligibility("ELIGIBLE");
        db.sql("UPDATE compliance_requirements SET mandatory=false WHERE id=:id").param("id",requirement).update();
        evidence("REVOKED","CLEAN","NULL");
        assertThat(eligibility("ELIGIBLE").get("evidence").size()).isZero();
    }

    @Test
    void competingReviewersCannotDecideOutOfSequenceOrReplay() throws Exception {
        publish(2,0,25);
        var request=assign(assign(start(),1,firstReviewer),2,secondReviewer);
        String id=request.get("id").asText();
        int revision=request.get("revision").asInt();
        var a=send(first,step(id,1)+"/decision","POST",Map.of("decision","APPROVED","reason","Stage one","revision",revision));
        var b=send(second,step(id,2)+"/decision","POST",Map.of("decision","REJECTED","reason","Premature decision","revision",revision));
        assertThat(List.of(a.join().statusCode(),b.join().statusCode())).containsExactly(200,409);
        decide(409,first,request,1,"APPROVED");
        var current=JSON.readTree(a.join().body());
        var finalDecision=decide(200,second,current,2,"APPROVED");
        assertThat(finalDecision.get("status").asText()).isEqualTo("APPROVED");
        assertThat(decisionCount()).isEqualTo(2);
    }

    @Test
    void concurrentConflictingDecisionsOnOneAssignedStepCommitOnce() throws Exception {
        publish(1,0,25);
        var request=assign(start(),1,firstReviewer);
        String endpoint=step(request.get("id").asText(),1)+"/decision";
        int rev=request.get("revision").asInt();
        var a=send(first,endpoint,"POST",Map.of("decision","APPROVED","reason","Approve","revision",rev));
        var b=send(first,endpoint,"POST",Map.of("decision","REJECTED","reason","Reject","revision",rev));
        assertThat(List.of(a.join().statusCode(),b.join().statusCode())).containsExactlyInAnyOrder(200,409);
        assertThat(decisionCount()).isEqualTo(1);
    }

    @Test
    void reviewNeedsRoleAssignmentAndIndependence() throws Exception {
        publish(1,0,25);
        var request=start();
        link(firstReviewer);
        check(403,admin,step(request.get("id").asText(),1)+"/assignment","PUT",
                Map.of("reviewerId",firstReviewer,"revision",0));
        var assigned=assign(request,1,secondReviewer);
        decide(403,first,assigned,1,"APPROVED");
        decide(403,supplierUser,assigned,1,"APPROVED");
        decide(403,admin,assigned,1,"APPROVED");
        link(secondReviewer);
        decide(403,second,assigned,1,"APPROVED");
        assertThat(decisionCount()).isZero();
    }

    @Test
    void foreignTenantAndUnlinkedSupplierCannotAccessRecords() throws Exception {
        publish(1,0,25);
        var request=start();
        check(404,outsider,base()+"/eligibility","GET",null);
        check(404,outsider,base().replace(org.toString(),foreignOrg.toString())+"/eligibility","GET",null);
        check(404,outsider,base()+"/history","GET",null);
        check(404,outsider,step(request.get("id").asText(),1)+"/assignment","PUT",Map.of("reviewerId",firstReviewer,"revision",0));
        check(401,null,base()+"/eligibility","GET",null);
        check(403,supplierUser,base()+"/eligibility","GET",null);
        UUID other=db.sql("""
                INSERT INTO suppliers(organization_id,name,contact_email,country,status) VALUES(:org,'Unlinked','u@example.test','GB','ACTIVE') RETURNING id
                """).param("org",org).query(UUID.class).single();
        check(404,supplierUser,prefix()+"/suppliers/"+other+"/history","GET",null);
    }

    @Test
    void rejectionAndRequestedChangesAllowResubmissionAndPreserveHistory() throws Exception {
        publish(1,0,25);
        var request=assign(start(),1,firstReviewer);
        decide(200,first,request,1,"CHANGES_REQUESTED");
        expectReason("INELIGIBLE","APPROVAL_CHANGES_REQUESTED");
        request=assign(start(),1,firstReviewer);
        decide(200,first,request,1,"REJECTED");
        expectReason("INELIGIBLE","APPROVAL_REJECTED");
        request=assign(start(),1,firstReviewer);
        decide(200,first,request,1,"APPROVED");
        var history=check(200,procurement,base()+"/history","GET",null);
        assertThat(history.get("requests").size()).isEqualTo(3);
        assertThat(decisionCount()).isEqualTo(3);
    }

    @Test
    void replayingAnOldSubmissionCannotCreateAResubmission() throws Exception {
        publish(1,0,25);
        var key=UUID.randomUUID();
        var request=assign(start(key),1,firstReviewer);
        decide(200,first,request,1,"REJECTED");
        assertThat(start(key).get("status").asText()).isEqualTo("REJECTED");
        assertThat(start().get("status").asText()).isEqualTo("PENDING");
        assertThat(check(200,procurement,base()+"/history","GET",null).get("requests").size()).isEqualTo(2);
    }

    @Test
    void expirationBoundaryUsesDatabaseTimeWithoutBackgroundTask() throws Exception {
        approve();
        UUID version=evidence("APPROVED","CLEAN","statement_timestamp()+interval '2 seconds'");
        OffsetDateTime boundary=db.sql("SELECT expires_at FROM document_versions WHERE id=:id")
                .param("id",version).query(OffsetDateTime.class).single();
        eligibility("ELIGIBLE");
        db.sql("SELECT pg_sleep(GREATEST(0, EXTRACT(EPOCH FROM (:at - clock_timestamp()))))")
                .param("at",boundary).query((rs,row)->true).single();
        var evaluated=expectReason("INELIGIBLE","MANDATORY_DOCUMENT_EXPIRED");
        assertThat(Instant.parse(evaluated.get("evaluatedAt").asText())).isAfterOrEqualTo(boundary.toInstant());
    }

    @Test
    void riskSnapshotIsReproducibleAndSafeToReplayAfterPolicyChange() throws Exception {
        publish(1,0,25);
        var key=UUID.randomUUID();
        var assessment=check(200,procurement,base()+"/risk/assessments","POST",Map.of("idempotencyKey",key));
        assertThat(assessment.get("score").asInt()).isEqualTo(25);
        publish(1,1,65);
        var replay=check(200,procurement,base()+"/risk/assessments","POST",Map.of("idempotencyKey",key));
        var data=check(200,procurement,base()+"/risk","GET",null);
        assertThat(replay).isEqualTo(assessment);
        assertThat(data.at("/current/score").asInt()).isEqualTo(65);
        assertThat(data.at("/history/0/policyVersion").asInt()).isEqualTo(1);
        int reproduced=0;
        for(var factor:assessment.get("factors")) reproduced+=factor.get("count").asInt()*factor.get("weight").asInt();
        assertThat(Math.min(100,reproduced)).isEqualTo(assessment.get("score").asInt());
        assertThat(data.get("history").size()).isEqualTo(1);
    }

    @Test
    void flywayHistoryAndDocumentVersionsReviewsAndAuditRemainIntact() throws Exception {
        var version=evidence("APPROVED","CLEAN","NULL");
        db.sql("INSERT INTO document_reviews(organization_id,version_id,reviewer_id,decision) VALUES(:org,:id,:reviewer,'APPROVED')")
                .param("org",org).param("id",version).param("reviewer",firstReviewer).update();
        db.sql("""
                INSERT INTO document_audit_events(organization_id,version_id,actor_id,action,after_state)
                VALUES(:org,:id,:reviewer,'REVIEW_DECISION','APPROVED')
                """).param("org",org).param("id",version).param("reviewer",firstReviewer).update();
        approve();
        eligibility("ELIGIBLE");
        assertThat(db.sql("SELECT version FROM flyway_schema_history WHERE success AND version IN ('1','2','3','4') ORDER BY installed_rank")
                .query(String.class).list()).containsExactly("1","2","3","4");
        assertThat(db.sql("SELECT count(*) FROM document_reviews WHERE version_id=:id").param("id",version).query(Long.class).single()).isEqualTo(1);
        assertThat(db.sql("SELECT count(*) FROM document_audit_events WHERE version_id=:id").param("id",version).query(Long.class).single()).isEqualTo(1);
        assertThatThrownBy(()->db.sql("DELETE FROM supplier_approval_decisions WHERE organization_id=:org")
                .param("org",org).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID member(UUID workspace,String subject,String role) {
        UUID id=db.sql("INSERT INTO app_users(oidc_issuer,oidc_subject) VALUES(:issuer,:subject) RETURNING id")
                .param("issuer",ISSUER).param("subject",subject).query(UUID.class).single();
        db.sql("INSERT INTO memberships(organization_id,user_id,role) VALUES(:org,:id,:role)")
                .param("org",workspace).param("id",id).param("role",role).update();
        return id;
    }

    private void link(UUID id) {
        db.sql("INSERT INTO supplier_contacts(organization_id,supplier_id,user_id) VALUES(:org,:supplier,:id)")
                .param("org",org).param("supplier",supplier).param("id",id).update();
    }

    private UUID evidence(String state,String scan,String expirySql) {
        db.sql("""
                INSERT INTO compliance_documents(organization_id,supplier_id,requirement_id)
                VALUES(:org,:supplier,:requirement) ON CONFLICT DO NOTHING
                """).param("org",org).param("supplier",supplier).param("requirement",requirement).update();
        return db.sql("""
                INSERT INTO document_versions(organization_id,document_id,number,state,scan_status,filename,size_bytes,sha256,
                    reviewer_id,created_by,expires_at)
                SELECT :org,d.id,(SELECT COALESCE(max(v.number),0)+1 FROM document_versions v WHERE v.document_id=d.id),
                    :state,:scan,'insurance.pdf',1,repeat('a',64),:reviewer,:contact,
                """+expirySql+" FROM compliance_documents d WHERE d.organization_id=:org AND d.supplier_id=:supplier AND d.requirement_id=:requirement RETURNING id")
                .param("org",org).param("supplier",supplier).param("requirement",requirement).param("state",state)
                .param("scan",scan).param("reviewer",firstReviewer).param("contact",contact).query(UUID.class).single();
    }
    private void approve() throws Exception { publish(1,0,25); decide(200,first,assign(start(),1,firstReviewer),1,"APPROVED"); }
    private void publish(int steps,int expected,int missing) throws Exception {
        check(201,admin,prefix()+"/policies","POST",Map.of("name","QA policy","steps",steps,"expectedVersion",expected,
                "separationOfDuties",true,"weights",Map.of("MISSING_EVIDENCE",missing,"RECENT_EXPIRY",15,
                "REPEATED_REJECTION",10,"INACTIVE_ONBOARDING",30,"OPEN_ISSUES",20)));
    }
    private JsonNode start() throws Exception { return start(UUID.randomUUID()); }
    private JsonNode start(UUID key) throws Exception {
        return check(201,supplierUser,base()+"/requests","POST",Map.of("idempotencyKey",key));
    }
    private JsonNode assign(JsonNode request,int number,UUID reviewer) throws Exception {
        return check(200,admin,step(request.get("id").asText(),number)+"/assignment","PUT",
                Map.of("reviewerId",reviewer,"revision",request.get("revision").asInt()));
    }
    private JsonNode decide(int code,String actor,JsonNode request,int number,String decision) throws Exception {
        return check(code,actor,step(request.get("id").asText(),number)+"/decision","POST",
                Map.of("decision",decision,"reason","QA decision","revision",request.get("revision").asInt()));
    }
    private JsonNode eligibility(String expected) throws Exception {
        var result=check(200,procurement,base()+"/eligibility","GET",null);
        assertThat(result.get("status").asText()).isEqualTo(expected);
        return result;
    }
    private JsonNode expectReason(String status,String code) throws Exception {
        var result=eligibility(status);
        assertThat(result.get("reasons").toString()).contains("\"code\":\""+code+"\"");
        return result;
    }
    private long decisionCount() { return db.sql("SELECT count(*) FROM supplier_approval_decisions WHERE organization_id=:org")
            .param("org",org).query(Long.class).single(); }
    private String prefix() { return "/api/v1/approvals/"+org; }
    private String base() { return prefix()+"/suppliers/"+supplier; }
    private String step(String id,int number) { return prefix()+"/requests/"+id+"/steps/"+number; }
    private JsonNode check(int status,String subject,String path,String verb,Object body) throws Exception {
        var response=send(subject,path,verb,body).get();
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return response.body().isBlank()?null:JSON.readTree(response.body());
    }
    private CompletableFuture<HttpResponse<String>> send(String subject,String path,String verb,Object payload) {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(15));
        if(subject!=null) request.header("Authorization","Bearer "+subject);
        if(payload!=null) request.header("Content-Type","application/json");
        return http.sendAsync(request.method(verb,payload==null?HttpRequest.BodyPublishers.noBody():
                HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(payload))).build(),HttpResponse.BodyHandlers.ofString());
    }
}
