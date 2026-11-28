package com.supplyguard.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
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

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
    "server.address=127.0.0.1","supplyguard.email.enabled=true","supplyguard.email.provider=mock",
    "supplyguard.email.suppression-key=qa-test-key-material-with-at-least-thirty-two-bytes",
    "supplyguard.email.webhook-secret=test-fixture-only-not-a-credential",
    "supplyguard.email.from=SUPPLYGUARD <qa@example.test>","supplyguard.email.app-url=https://qa.example.test",
    "supplyguard.email.worker-ms=600000","supplyguard.operations.worker-ms=600000","supplyguard.operations.monitor-ms=600000"})
@EnabledIfEnvironmentVariable(named="SUPPLYGUARD_TEST_DB_URL",matches=".+")
class NotificationEmailPostgresTest {
    private static final String ISSUER="http://localhost:8081/realms/supplyguard";
    @Autowired JdbcClient db;
    @Autowired NotificationWorker notificationWorker;
    @Autowired NotificationEmailWorker emailWorker;
    @Autowired EmailPreferenceService emailPreferences;
    @Autowired NotificationEmailRetention emailRetention;
    @LocalServerPort int port;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean EmailDeliveryProvider provider;
    private final Map<String,Jwt> tokens=new ConcurrentHashMap<>();
    private final HttpClient http=HttpClient.newHttpClient();
    private final UUID org=UUID.randomUUID(),foreign=UUID.randomUUID(),supplier=UUID.randomUUID();
    private final String employee=UUID.randomUUID().toString(),outsider=UUID.randomUUID().toString();
    private final String employeeEmail="employee+"+UUID.randomUUID()+"@example.test";
    private final String providerMessageId="mock-provider-"+UUID.randomUUID();
    private UUID employeeId,job;

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url",()->System.getenv("SUPPLYGUARD_TEST_DB_URL"));
    }

    @BeforeEach
    void fixtures() {
        reset(provider);
        doReturn(providerMessageId).when(provider).send(any(),anyString());
        db.sql("UPDATE notification_jobs SET status='CANCELLED' WHERE status='PENDING'").update();
        db.sql("UPDATE notification_email_outbox SET status='CANCELLED',claimed_at=NULL WHERE status IN ('PENDING','PROCESSING')").update();
        when(decoder.decode(anyString())).thenAnswer(call->tokens.get(call.getArgument(0)));
        db.sql("INSERT INTO organizations(id,name) VALUES(:org,'Email QA'),(:foreign,'Foreign Email QA')")
            .param("org",org).param("foreign",foreign).update();
        employeeId=member(org,employee,"PROCUREMENT");
        member(foreign,outsider,"ADMIN");
        db.sql("""
            INSERT INTO suppliers(id,organization_id,name,contact_email,country,status)
            VALUES(:supplier,:org,'Email fixture','supplier@example.test','GB','ACTIVE')
            """).param("supplier",supplier).param("org",org).update();
    }

    @Test
    void onlyVerifiedTenantMemberCanOptInAndEmailOutboxDoesNotChangeInboxDelivery() throws Exception {
        String preference=path()+"/notifications/email-preference";
        assertThat(call(token(employee,employeeEmail,false),preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(400);
        assertThat(db.sql("SELECT count(*) FROM notification_email_preferences WHERE organization_id=:org")
            .param("org",org).query(Long.class).single()).isZero();
        var initial=call(token(employee,employeeEmail,true),preference,"GET","");
        assertThat(initial.statusCode()).isEqualTo(200);
        assertThat(initial.body()).contains("\"enabled\":false","\"canEnable\":true").doesNotContain(employeeEmail);
        assertThat(call(token(outsider,"foreign@example.test",true),preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(404);

        String verified=token(employee,employeeEmail,true,"es-MX");
        var enabled=call(verified,preference,"PUT","{\"enabled\":true}");
        assertThat(enabled.statusCode()).isEqualTo(200);
        assertThat(enabled.body()).contains("\"enabled\":true").doesNotContain(employeeEmail);
        assertThat(call(verified,preference,"GET","").body()).contains("\"enabled\":true").doesNotContain(employeeEmail);
        assertThat(db.sql("SELECT locale FROM notification_email_preferences WHERE organization_id=:org AND user_id=:user")
            .param("org",org).param("user",employeeId).query(String.class).single()).isEqualTo("es");
        job=insertJob("email-opt-in");
        notificationWorker.process();
        assertThat(jobStatus(job)).isEqualTo("DELIVERED");
        assertThat(count("notification_inbox",job)).isEqualTo(1);
        assertThat(emailOutboxCount(job)).isEqualTo(1);

        emailWorker.process();
        assertThat(emailStatus(job)).isEqualTo("SENT");
        assertThat(emailAttemptOutcomes(job)).containsExactly("SENT");
        var captured=ArgumentCaptor.forClass(EmailMessage.class);
        verify(provider).send(captured.capture(),anyString());
        assertThat(captured.getValue().to()).isEqualTo(List.of(employeeEmail));
        assertThat(captured.getValue().subject()).isEqualTo("Hay una actualización de incorporación de proveedor");
        emailWorker.process();
        verify(provider,times(1)).send(any(),anyString());

        call(verified,preference,"PUT","{\"enabled\":false}");
        UUID afterOptOut=insertJob("email-opt-out");
        notificationWorker.process();
        assertThat(jobStatus(afterOptOut)).isEqualTo("DELIVERED");
        assertThat(count("notification_inbox",afterOptOut)).isEqualTo(1);
        assertThat(emailOutboxCount(afterOptOut)).isZero();
    }

    @Test
    void retryUsesSameIdempotencyKeyAndProviderFailureCannotUndoInAppDelivery() throws Exception {
        String preference=path()+"/notifications/email-preference";
        String verified=token(employee,employeeEmail,true);
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(200);
        job=insertJob("email-retry");
        notificationWorker.process();
        when(provider.send(any(),anyString())).thenThrow(new EmailProviderException(true,"HTTP_503"));
        emailWorker.process();
        assertThat(jobStatus(job)).isEqualTo("DELIVERED");
        assertThat(emailStatus(job)).isEqualTo("PENDING");
        assertThat(emailAttemptOutcomes(job)).containsExactly("FAILED");
        String firstKey=emailIdempotency(job);
        db.sql("UPDATE notification_email_outbox SET available_at=statement_timestamp() WHERE notification_job_id=:id")
            .param("id",job).update();
        doReturn("mock-provider-message-id").when(provider).send(any(),anyString());
        emailWorker.process();
        assertThat(emailStatus(job)).isEqualTo("SENT");
        assertThat(emailAttemptOutcomes(job)).containsExactly("FAILED","SENT");
        assertThat(emailIdempotency(job)).isEqualTo(firstKey);
    }

    @Test
    void staleFinalAttemptIsMarkedDeadWithoutViolatingAttemptLimit() throws Exception {
        String preference=path()+"/notifications/email-preference";
        String verified=token(employee,employeeEmail,true);
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(200);
        job=insertJob("email-final-stale-attempt");
        notificationWorker.process();
        db.sql("UPDATE notification_email_outbox SET status='PROCESSING',attempts=5,claimed_at=statement_timestamp()-interval '3 minutes' WHERE notification_job_id=:id")
            .param("id",job).update();

        emailWorker.process();

        assertThat(emailStatus(job)).isEqualTo("DEAD");
        assertThat(db.sql("SELECT failure_code FROM notification_email_outbox WHERE notification_job_id=:id")
            .param("id",job).query(String.class).single()).isEqualTo("MAX_ATTEMPTS_EXHAUSTED");
        verifyNoInteractions(provider);
    }

    @Test
    void optOutCancelsClaimedMessageBeforeProviderDelivery() throws Exception {
        String preference=path()+"/notifications/email-preference";
        String verified=token(employee,employeeEmail,true);
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(200);
        job=insertJob("email-opt-out-claimed");
        notificationWorker.process();
        db.sql("UPDATE notification_email_outbox SET status='PROCESSING',attempts=1,claimed_at=statement_timestamp() WHERE notification_job_id=:id")
            .param("id",job).update();

        assertThat(call(verified,preference,"PUT","{\"enabled\":false}").statusCode()).isEqualTo(200);
        emailWorker.process();

        assertThat(emailStatus(job)).isEqualTo("CANCELLED");
        verifyNoInteractions(provider);
    }

    @Test
    void optOutWaitsForAnAlreadyStartedBoundedDeliveryToCommit() throws Exception {
        String preference=path()+"/notifications/email-preference";
        String verified=token(employee,employeeEmail,true);
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(200);
        job=insertJob("email-opt-out-during-send");
        notificationWorker.process();

        var providerStarted=new CountDownLatch(1);
        var releaseProvider=new CountDownLatch(1);
        var optOutStarted=new CountDownLatch(1);
        doAnswer(invocation->{
            providerStarted.countDown();
            if(!releaseProvider.await(10,TimeUnit.SECONDS))throw new IllegalStateException("test provider release timed out");
            return "mock-provider-message-id";
        }).when(provider).send(any(),anyString());

        try(var pool=Executors.newFixedThreadPool(2)) {
            var send=pool.submit(emailWorker::process);
            assertThat(providerStarted.await(5,TimeUnit.SECONDS)).isTrue();
            var optOut=pool.submit(()->{
                optOutStarted.countDown();
                return emailPreferences.update(tokens.get(verified),org,false);
            });
            assertThat(optOutStarted.await(2,TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(()->optOut.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            releaseProvider.countDown();
            send.get(5,TimeUnit.SECONDS);
            assertThat(optOut.get(5,TimeUnit.SECONDS).enabled()).isFalse();
        } finally {
            releaseProvider.countDown();
        }

        assertThat(emailStatus(job)).isEqualTo("SENT");
        assertThat(db.sql("SELECT email_enabled FROM notification_email_preferences WHERE organization_id=:org AND user_id=:user")
            .param("org",org).param("user",employeeId).query(Boolean.class).single()).isFalse();
        emailWorker.process();
        verify(provider,times(1)).send(any(),anyString());
    }

    @Test
    void complaintWebhookSuppressesAddressAndReplayCannotChangeStateTwice() throws Exception {
        String verified=token(employee,employeeEmail,true);
        String preference=path()+"/notifications/email-preference";
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(200);
        job=insertJob("email-complaint");
        notificationWorker.process();
        emailWorker.process();
        assertThat(emailStatus(job)).isEqualTo("SENT");

        String body="{\"type\":\"email.complained\",\"data\":{\"email_id\":\""+providerMessageId+"\",\"to\":[\""+employeeEmail+"\"]}}";
        assertThat(call(verified,preference,"PUT","{\"enabled\":false}").statusCode()).isEqualTo(200);
        String eventId="evt-complaint-"+UUID.randomUUID();
        var response=webhook(eventId,body);
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(409);
        assertThat(db.sql("SELECT email_enabled FROM notification_email_preferences WHERE organization_id=:org AND user_id=:user")
            .param("org",org).param("user",employeeId).query(Boolean.class).single()).isFalse();
        assertThat(db.sql("SELECT suppression_reason FROM notification_email_address_controls WHERE email_hash=:hash")
            .param("hash",new EmailAddressHasher("qa-test-key-material-with-at-least-thirty-two-bytes").hash(employeeEmail))
            .query(String.class).single()).isEqualTo("COMPLAINT");
        assertThat(webhook(eventId,body).statusCode()).isEqualTo(204);
        assertThat(db.sql("SELECT count(*) FROM notification_email_webhook_events WHERE message_id=:id")
            .param("id",eventId).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void temporaryBounceDoesNotDisableVerifiedRecipient() throws Exception {
        String verified=token(employee,employeeEmail,true);
        assertThat(call(verified,path()+"/notifications/email-preference","PUT","{\"enabled\":true}").statusCode()).isEqualTo(200);
        job=insertJob("email-temp-bounce"); notificationWorker.process(); emailWorker.process();
        String body="{\"type\":\"email.bounced\",\"data\":{\"email_id\":\""+providerMessageId+"\",\"to\":[\""+employeeEmail+"\"],\"bounce\":{\"type\":\"Transient\",\"subType\":\"MailboxFull\"}}}";
        assertThat(webhook("evt-temp-bounce-"+UUID.randomUUID(),body).statusCode()).isEqualTo(204);
        assertThat(db.sql("SELECT email_enabled FROM notification_email_preferences WHERE organization_id=:org AND user_id=:user")
            .param("org",org).param("user",employeeId).query(Boolean.class).single()).isTrue();
    }

    @Test
    void permanentBounceSuppressesRecipientAndPreventsReenrollment() throws Exception {
        String verified=token(employee,employeeEmail,true);
        String preference=path()+"/notifications/email-preference";
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(200);
        job=insertJob("email-permanent-bounce"); notificationWorker.process(); emailWorker.process();
        String body="{\"type\":\"email.bounced\",\"data\":{\"email_id\":\""+providerMessageId+"\",\"to\":[\""+employeeEmail+"\"],\"bounce\":{\"type\":\"Permanent\",\"subType\":\"MessageRejected\"}}}";
        assertThat(webhook("evt-permanent-bounce-"+UUID.randomUUID(),body).statusCode()).isEqualTo(204);
        assertThat(call(verified,preference,"PUT","{\"enabled\":true}").statusCode()).isEqualTo(409);
        assertThat(db.sql("SELECT suppression_reason FROM notification_email_address_controls WHERE email_hash=:hash")
            .param("hash",new EmailAddressHasher("qa-test-key-material-with-at-least-thirty-two-bytes").hash(employeeEmail))
            .query(String.class).single()).isEqualTo("PERMANENT_BOUNCE");
    }

    @Test
    void signedFeedbackArrivingBeforeProviderMessageCommitCanRetry() throws Exception {
        String unknownProviderId="not-recorded-"+UUID.randomUUID();
        String body="{\"type\":\"email.complained\",\"data\":{\"email_id\":\""+unknownProviderId+"\",\"to\":[\""+employeeEmail+"\"]}}";
        String eventId="evt-early-"+UUID.randomUUID();
        HttpResponse<String> early = webhook(eventId,body);
        assertThat(early.statusCode()).as("early signed feedback response headers="+early.headers().map().keySet()).isEqualTo(503);
        assertThat(db.sql("SELECT count(*) FROM notification_email_webhook_events WHERE message_id=:id")
            .param("id",eventId).query(Long.class).single()).isZero();
    }

    @Test
    void retentionPurgesOldTerminalOutboxAttemptsAndWebhookMetadata() {
        job=insertJob("email-retention");
        UUID outbox=db.sql("""
            INSERT INTO notification_email_outbox(organization_id,notification_job_id,recipient_id,status,attempts,created_at,sent_at)
            VALUES(:org,:job,:recipient,'SENT',1,statement_timestamp()-interval '366 days',statement_timestamp()-interval '366 days') RETURNING id
            """).param("org",org).param("job",job).param("recipient",employeeId).query(UUID.class).single();
        db.sql("INSERT INTO notification_email_attempts(outbox_id,attempt,outcome) VALUES(:id,1,'SENT')").param("id",outbox).update();
        String eventId="evt-retention-"+UUID.randomUUID();
        db.sql("INSERT INTO notification_email_webhook_events(message_id,event_type,received_at) VALUES(:id,'email.bounced',statement_timestamp()-interval '366 days')")
            .param("id",eventId).update();

        assertThat(emailRetention.purgeExpired()).isGreaterThanOrEqualTo(1);
        assertThat(db.sql("SELECT count(*) FROM notification_email_outbox WHERE id=:id").param("id",outbox).query(Long.class).single()).isZero();
        assertThat(db.sql("SELECT count(*) FROM notification_email_attempts WHERE outbox_id=:id").param("id",outbox).query(Long.class).single()).isZero();
        assertThat(db.sql("SELECT count(*) FROM notification_email_webhook_events WHERE message_id=:id").param("id",eventId).query(Long.class).single()).isZero();
    }

    private UUID member(UUID workspace,String subject,String role) {
        UUID id=db.sql("INSERT INTO app_users(oidc_issuer,oidc_subject) VALUES(:issuer,:subject) RETURNING id")
            .param("issuer",ISSUER).param("subject",subject).query(UUID.class).single();
        db.sql("INSERT INTO memberships(organization_id,user_id,role) VALUES(:org,:user,:role)")
            .param("org",workspace).param("user",id).param("role",role).update();
        return id;
    }
    private String token(String subject,String email,boolean verified) {
        return token(subject,email,verified,"en-US");
    }
    private String token(String subject,String email,boolean verified,String locale) {
        String token=UUID.randomUUID().toString();
        tokens.put(token,Jwt.withTokenValue(token).header("alg","RS256").issuer(ISSUER).subject(subject)
            .claim("email",email).claim("email_verified",verified).claim("locale",locale).build());
        return token;
    }
    private UUID insertJob(String key) {
        return db.sql("""
            INSERT INTO notification_jobs(organization_id,supplier_id,recipient_id,event_key,kind)
            VALUES(:org,:supplier,:recipient,:key,'INVITATION_CREATED') RETURNING id
            """).param("org",org).param("supplier",supplier).param("recipient",employeeId).param("key",key).query(UUID.class).single();
    }
    private HttpResponse<String> call(String token,String path,String method,String body) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(java.time.Duration.ofSeconds(20))
            .header("Authorization","Bearer "+token).header("Content-Type","application/json")
            .method(method,HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request,HttpResponse.BodyHandlers.ofString());
    }
    private HttpResponse<String> webhook(String eventId,String body) throws Exception {
        String timestamp=Long.toString(java.time.Instant.now().getEpochSecond());
        byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] secret=java.util.Base64.getDecoder().decode("dGVzdC13ZWJob29rLXNpZ25pbmcta2V5");
        var mac=javax.crypto.Mac.getInstance("HmacSHA256"); mac.init(new javax.crypto.spec.SecretKeySpec(secret,"HmacSHA256"));
        mac.update((eventId+"."+timestamp+".").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String signature=java.util.Base64.getEncoder().encodeToString(mac.doFinal(bytes));
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/webhooks/resend"))
            .timeout(java.time.Duration.ofSeconds(20)).header("svix-id",eventId).header("svix-timestamp",timestamp)
            .header("svix-signature","v1,"+signature).header("Content-Type","application/json")
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
        return http.send(request,HttpResponse.BodyHandlers.ofString());
    }
    private long count(String table,UUID id) {
        return db.sql("SELECT count(*) FROM "+table+" WHERE job_id=:id").param("id",id).query(Long.class).single();
    }
    private long emailOutboxCount(UUID id) {
        return db.sql("SELECT count(*) FROM notification_email_outbox WHERE notification_job_id=:id").param("id",id).query(Long.class).single();
    }
    private String jobStatus(UUID id) {return db.sql("SELECT status FROM notification_jobs WHERE id=:id").param("id",id).query(String.class).single();}
    private String emailStatus(UUID id) {return db.sql("SELECT status FROM notification_email_outbox WHERE notification_job_id=:id").param("id",id).query(String.class).single();}
    private String emailIdempotency(UUID id) {return db.sql("SELECT idempotency_key FROM notification_email_outbox WHERE notification_job_id=:id").param("id",id).query(String.class).single();}
    private List<String> emailAttemptOutcomes(UUID id) {
        return db.sql("SELECT a.outcome FROM notification_email_attempts a JOIN notification_email_outbox e ON e.id=a.outbox_id WHERE e.notification_job_id=:id ORDER BY a.attempt")
            .param("id",id).query(String.class).list();
    }
    private String path(){return "/api/v1/operations/"+org;}
}
