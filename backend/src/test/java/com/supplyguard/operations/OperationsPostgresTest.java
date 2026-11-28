package com.supplyguard.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "server.address=127.0.0.1","supplyguard.operations.worker-ms=600000","supplyguard.operations.monitor-ms=600000"})
@EnabledIfEnvironmentVariable(named="SUPPLYGUARD_TEST_DB_URL",matches=".+")
class OperationsPostgresTest {
    private static final String ISSUER="http://localhost:8081/realms/supplyguard";
    private static final JsonMapper JSON=JsonMapper.builder().build();
    @Autowired JdbcClient db;
    @Autowired NotificationWorker worker;
    @LocalServerPort int port;
    @MockitoBean JwtDecoder decoder;
    private final HttpClient client=HttpClient.newHttpClient();
    private final UUID org=UUID.randomUUID(),foreign=UUID.randomUUID(),supplier=UUID.randomUUID();
    private final String employee=UUID.randomUUID().toString(), outsider=UUID.randomUUID().toString(),
        contact=UUID.randomUUID().toString(), reviewer=UUID.randomUUID().toString();
    private UUID employeeId,contactId,reviewerId,request,document,requirement;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",()->System.getenv("SUPPLYGUARD_TEST_DB_URL"));
    }

    @BeforeEach
    void fixtures() {
        when(decoder.decode(anyString())).thenAnswer(call->Jwt.withTokenValue(call.getArgument(0))
            .header("alg","RS256").issuer(ISSUER).subject(call.getArgument(0)).build());
        db.sql("INSERT INTO organizations(id,name) VALUES(:org,'Operations QA'),(:foreign,'Other QA')")
            .param("org",org).param("foreign",foreign).update();
        employeeId=member(org,employee,"PROCUREMENT");
        reviewerId=member(org,reviewer,"REVIEWER");
        contactId=member(org,contact,"SUPPLIER");
        member(foreign,outsider,"ADMIN");
        db.sql("""
            INSERT INTO suppliers(id,organization_id,name,contact_email,country,status)
            VALUES(:supplier,:org,'Ops fixture','ops@example.test','GB','ACTIVE')
            """).param("supplier",supplier).param("org",org).update();
        db.sql("INSERT INTO supplier_contacts VALUES(:org,:supplier,:user)")
            .param("org",org).param("supplier",supplier).param("user",contactId).update();
        db.sql("INSERT INTO approval_policies(organization_id) VALUES(:org)").param("org",org).update();
        db.sql("""
            INSERT INTO approval_policy_versions(organization_id,version,name,step_count,separation_of_duties,published_by)
            VALUES(:org,1,'Operations test',1,true,:actor)
            """).param("org",org).param("actor",employeeId).update();
        request=db.sql("""
            INSERT INTO supplier_approval_requests(organization_id,supplier_id,policy_version,submitted_by,status,submitted_at)
            VALUES(:org,:supplier,1,:actor,'PENDING',now()-interval '8 days') RETURNING id
            """).param("org",org).param("supplier",supplier).param("actor",contactId).query(UUID.class).single();
        db.sql("INSERT INTO supplier_approval_steps(organization_id,request_id,step_number) VALUES(:org,:request,1)")
            .param("org",org).param("request",request).update();
        UUID definition=db.sql("INSERT INTO document_definitions(organization_id,code) VALUES(:org,'INSURANCE') RETURNING id")
            .param("org",org).query(UUID.class).single();
        requirement=db.sql("""
            INSERT INTO compliance_requirements(organization_id,definition_id,name,description,country,mandatory,enabled,reviewer_id)
            VALUES(:org,:def,'Insurance','Current certificate','GB',true,true,:reviewer) RETURNING id
            """).param("org",org).param("def",definition).param("reviewer",reviewerId).query(UUID.class).single();
        document=db.sql("""
            INSERT INTO compliance_documents(organization_id,supplier_id,requirement_id) VALUES(:org,:supplier,:req) RETURNING id
            """).param("org",org).param("supplier",supplier).param("req",requirement).query(UUID.class).single();
    }

    @Test
    void countsDrillsAndExpiryWindowAgreeWithAuthoritativeEvidence() throws Exception {
        var initial=read(employee,path()+"/dashboard");
        assertThat(initial.at("/counts/missing").asInt()).isEqualTo(1);
        assertThat(initial.at("/counts/ineligible").asInt()).isEqualTo(1);
        assertThat(initial.at("/counts/overdue").asInt()).isEqualTo(1);
        assertThat(read(employee,path()+"/records?filter=MISSING").get(0).get("supplierId").asText()).isEqualTo(supplier.toString());
        addEvidence(1,10);
        db.sql("UPDATE supplier_approval_requests SET status='APPROVED',resolved_at=now() WHERE id=:id").param("id",request).update();
        var after=read(employee,path()+"/dashboard");
        assertThat(after.at("/counts/eligible").asInt()).isEqualTo(1);
        assertThat(after.at("/counts/expiring").asInt()).isEqualTo(1);
        assertThat(read(employee,path()+"/dashboard?days=7").at("/counts/expiring").asInt()).isZero();
        assertThat(read(employee,"/api/v1/approvals/"+org+"/suppliers/"+supplier+"/eligibility").get("status").asText()).isEqualTo("ELIGIBLE");
        addEvidence(2,-1);
        assertThat(read(employee,path()+"/dashboard").at("/counts/expired").asInt()).isEqualTo(1);
        assertThat(read(employee,"/api/v1/approvals/"+org+"/suppliers/"+supplier+"/eligibility").get("status").asText()).isEqualTo("INELIGIBLE");
    }

    @Test
    void scopedEndpointsAndLimitsDenyForeignAndSupplierAnalytics() throws Exception {
        assertThat(call(null,path()+"/dashboard","GET").statusCode()).isEqualTo(401);
        assertThat(call(outsider,path()+"/dashboard","GET").statusCode()).isEqualTo(404);
        assertThat(call(outsider,path()+"/activity","GET").statusCode()).isEqualTo(404);
        assertThat(call(outsider,path()+"/records?filter=MISSING","GET").statusCode()).isEqualTo(404);
        assertThat(call(outsider,path()+"/notifications","GET").statusCode()).isEqualTo(404);
        assertThat(call(contact,path()+"/dashboard","GET").statusCode()).isEqualTo(403);
        assertThat(call(employee,path()+"/dashboard?days=91","GET").statusCode()).isEqualTo(400);
        assertThat(call(employee,path()+"/activity?size=51","GET").statusCode()).isEqualTo(400);
        assertThat(call(employee,path()+"/records?filter=unknown","GET").statusCode()).isEqualTo(400);
    }

    @Test
    void expirySchedulingIsIdempotentAndInboxBelongsToRecipient() throws Exception {
        addEvidence(1,10);
        worker.monitor();
        worker.monitor();
        assertThat(count("notification_jobs",org,"EVIDENCE_EXPIRING")).isEqualTo(2);
        drain();
        drain();
        var employeeInbox=read(employee,path()+"/notifications");
        var first=employeeInbox.get("items").get(0);
        assertThat(first.get("kind").asText()).isEqualTo("EVIDENCE_EXPIRING");
        var endpoint=path()+"/notifications/"+first.get("id").asText()+"/read";
        assertThat(call(contact,endpoint,"PUT").statusCode()).isEqualTo(404);
        assertThat(call(employee,endpoint,"PUT").statusCode()).isEqualTo(204);
        assertThat(call(employee,endpoint,"PUT").statusCode()).isEqualTo(204);
        assertThat(read(employee,path()+"/notifications").get("unread").asInt()).isZero();
        assertThat(read(reviewer,path()+"/notifications").get("unread").asInt()).isZero();
        addEvidence(2,-1);
        worker.monitor();
        worker.monitor();
        assertThat(count("notification_jobs",org,"EVIDENCE_EXPIRED")).isEqualTo(2);
        db.sql("UPDATE memberships SET role='REVIEWER' WHERE organization_id=:org AND user_id=:actor")
            .param("org",org).param("actor",employeeId).update();
        assertThat(read(employee,path()+"/notifications").get("items").size()).isZero();
        assertThat(call(employee,endpoint,"PUT").statusCode()).isEqualTo(404);
    }

    @Test
    void deliveryStatusAndAttemptsAreRestrictedToTenantAdministrators() throws Exception {
        var admin=UUID.randomUUID().toString();
        member(org,admin,"ADMIN");
        UUID job=insertJob("admin-status");
        drain();
        assertThat(call(employee,path()+"/notification-jobs","GET").statusCode()).isEqualTo(403);
        assertThat(call(outsider,path()+"/notification-jobs/"+job+"/attempts","GET").statusCode()).isEqualTo(404);
        assertThat(read(admin,path()+"/notification-jobs?size=1").get(0).get("status").asText()).isEqualTo("DELIVERED");
        assertThat(read(admin,path()+"/notification-jobs/"+job+"/attempts").get(0).get("outcome").asText()).isEqualTo("DELIVERED");
        assertThat(db.sql("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank")
            .query(String.class).list()).containsExactly("1","2","3","4","5","6","7");
    }

    @Test
    void assignmentsAndAuditEventsEnqueueInTheSameTransaction() throws Exception {
        db.sql("UPDATE supplier_approval_steps SET reviewer_id=:id WHERE request_id=:request")
            .param("id",reviewerId).param("request",request).update();
        assertThat(count("notification_jobs",org,"REVIEWER_ASSIGNED")).isEqualTo(1);
        db.sql("""
            INSERT INTO supplier_audit_events(organization_id,supplier_id,actor_id,event_type)
            VALUES(:org,:supplier,:actor,'INVITATION_CREATED')
            """).param("org",org).param("supplier",supplier).param("actor",employeeId).update();
        assertThat(count("notification_jobs",org,"INVITATION_CREATED")).isEqualTo(1);
        drain();
        assertThat(read(reviewer,path()+"/notifications").get("items").get(0).get("kind").asText()).isEqualTo("REVIEWER_ASSIGNED");
        var event=read(employee,path()+"/activity?size=1").get(0);
        assertThat(event.get("actorId").asText()).isEqualTo(employeeId.toString());
        assertThat(event.get("kind").asText()).isEqualTo("INVITATION_CREATED");
    }

    @Test
    void failedInboxWriteRollsBackAndRetriesWithoutDuplicateDelivery() {
        UUID id=insertJob("retry");
        var trigger=breakDelivery(id);
        try {
            drain();
            assertThat(jobStatus(id)).isEqualTo("PENDING");
            assertThat(outcomes(id)).containsExactly("FAILED");
            assertThat(delivered(id)).isZero();
        } finally { removeFailure(trigger); }
        ready(id);
        drain();
        drain();
        assertThat(jobStatus(id)).isEqualTo("DELIVERED");
        assertThat(outcomes(id)).containsExactly("FAILED","DELIVERED");
        assertThat(delivered(id)).isEqualTo(1);
    }

    @Test
    void repeatedFailureReachesTerminalStateAndStopsRetrying() {
        UUID id=insertJob("dead");
        var trigger=breakDelivery(id);
        try {
            for(int i=0;i<6;i++) { ready(id);drain(); }
            assertThat(jobStatus(id)).isEqualTo("DEAD");
            assertThat(outcomes(id)).hasSize(5).containsOnly("FAILED");
            assertThat(delivered(id)).isZero();
        } finally { removeFailure(trigger); }
    }

    private UUID member(UUID workspace,String sub,String role) {
        UUID id=db.sql("INSERT INTO app_users(oidc_issuer,oidc_subject) VALUES(:issuer,:sub) RETURNING id")
            .param("issuer",ISSUER).param("sub",sub).query(UUID.class).single();
        db.sql("INSERT INTO memberships(organization_id,user_id,role) VALUES(:org,:user,:role)")
            .param("org",workspace).param("user",id).param("role",role).update();
        return id;
    }
    private void addEvidence(int number,int days) {
        db.sql("""
            INSERT INTO document_versions(organization_id,document_id,number,state,scan_status,filename,size_bytes,sha256,reviewer_id,created_by,expires_at)
            VALUES(:org,:doc,:number,'APPROVED','CLEAN','certificate.pdf',1,repeat('a',64),:reviewer,:actor,now()+:days*interval '1 day')
            """).param("org",org).param("doc",document).param("number",number).param("reviewer",reviewerId)
            .param("actor",contactId).param("days",days).update();
    }
    private long count(String table,UUID workspace,String kind) {
        return db.sql("SELECT count(*) FROM "+table+" WHERE organization_id=:org AND kind=:kind")
            .param("org",workspace).param("kind",kind).query(Long.class).single();
    }
    private UUID insertJob(String key) {
        return db.sql("""
            INSERT INTO notification_jobs(organization_id,supplier_id,recipient_id,event_key,kind)
            VALUES(:org,:supplier,:actor,:key,'INVITATION_CREATED') RETURNING id
            """).param("org",org).param("supplier",supplier).param("actor",employeeId).param("key",key).query(UUID.class).single();
    }
    private String breakDelivery(UUID id) {
        String name="fail_notice_"+id.toString().replace("-","");
        db.sql("""
            CREATE FUNCTION %s() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              IF NEW.job_id='%s'::uuid THEN RAISE EXCEPTION 'Controlled delivery failure'; END IF;
              RETURN NEW;
            END $$
            """.formatted(name,id)).update();
        db.sql("CREATE TRIGGER "+name+" BEFORE INSERT ON notification_inbox FOR EACH ROW EXECUTE FUNCTION "+name+"()").update();
        return name;
    }
    private void removeFailure(String name) {
        db.sql("DROP TRIGGER "+name+" ON notification_inbox").update();
        db.sql("DROP FUNCTION "+name+"()").update();
    }
    private void drain() { for(int batch=0;batch<20;batch++) worker.process(); }
    private void ready(UUID id) { db.sql("UPDATE notification_jobs SET available_at=now() WHERE id=:id").param("id",id).update(); }
    private String jobStatus(UUID id) { return db.sql("SELECT status FROM notification_jobs WHERE id=:id").param("id",id).query(String.class).single(); }
    private long delivered(UUID id) { return db.sql("SELECT count(*) FROM notification_inbox WHERE job_id=:id").param("id",id).query(Long.class).single(); }
    private java.util.List<String> outcomes(UUID id) {
        return db.sql("SELECT outcome FROM notification_attempts WHERE job_id=:id ORDER BY attempt").param("id",id).query(String.class).list();
    }
    private String path(){return "/api/v1/operations/"+org;}
    private JsonNode read(String subject,String path) throws Exception {
        var result=call(subject,path,"GET");
        assertThat(result.statusCode()).as(result.body()).isEqualTo(200);
        return JSON.readTree(result.body());
    }
    private HttpResponse<String> call(String subject,String path,String method) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(java.time.Duration.ofSeconds(20))
            .method(method,HttpRequest.BodyPublishers.noBody());
        if(subject!=null) request.header("Authorization","Bearer "+subject);
        return client.send(request.build(),HttpResponse.BodyHandlers.ofString());
    }
}
