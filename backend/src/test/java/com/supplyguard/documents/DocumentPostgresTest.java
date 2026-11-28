package com.supplyguard.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "spring.task.scheduling.enabled=false",
        "supplyguard.documents.storage=local",
        "supplyguard.documents.cleanup-delay-ms=600000"
})
@Import(DocumentPostgresTest.IsolatedFixtureStorage.class)
@ActiveProfiles("local-documents")
@EnabledIfEnvironmentVariable(named = "SUPPLYGUARD_TEST_DB_URL", matches = ".+")
class DocumentPostgresTest {
    private static final byte[] PDF = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
    private static final Path DIR = Path.of("target", "test-document-objects", UUID.randomUUID().toString()).toAbsolutePath();
    private static final String ISSUER = "http://localhost:8081/realms/supplyguard";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @TestConfiguration(proxyBeanMethods = false)
    static class IsolatedFixtureStorage {
        @Bean
        @Primary
        DocumentStorage isolatedTestStorage() {
            // Windows Defender removes EICAR test files from disk. Keep only this harmless fixture in memory;
            // ordinary uploads still exercise the real local filesystem storage implementation.
            var local = new DocumentStorage.Local(DIR);
            var eicarFixtures = new ConcurrentHashMap<UUID, byte[]>();
            return new DocumentStorage() {
                @Override public void write(UUID key, byte[] bytes) {
                    if (new String(bytes, StandardCharsets.US_ASCII).contains("EICAR-STANDARD-ANTIVIRUS-TEST-FILE")) {
                        eicarFixtures.put(key, bytes.clone());
                    } else local.write(key, bytes);
                }
                @Override public byte[] read(UUID key) {
                    var fixture = eicarFixtures.get(key);
                    return fixture == null ? local.read(key) : fixture.clone();
                }
                @Override public void delete(UUID key) {
                    eicarFixtures.remove(key);
                    local.delete(key);
                }
            };
        }
    }

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID org = UUID.randomUUID();
    private final UUID foreignOrg = UUID.randomUUID();
    private final UUID supplier = UUID.randomUUID();
    private final UUID otherSupplier = UUID.randomUUID();
    private final String contact = UUID.randomUUID().toString();
    private final String admin = UUID.randomUUID().toString();
    private final String reviewer = UUID.randomUUID().toString();
    private final String otherReviewer = UUID.randomUUID().toString();
    private final String procurement = UUID.randomUUID().toString();
    private final String outsider = UUID.randomUUID().toString();
    private UUID requirement;
    @Autowired private JdbcClient db;
    @Autowired private DocumentWorkflow workflow;
    @LocalServerPort private int port;
    @MockitoBean private JwtDecoder decoder;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SUPPLYGUARD_TEST_DB_URL"));
        registry.add("supplyguard.documents.directory", DIR::toString);
        registry.add("supplyguard.documents.scanner", () -> System.getenv().getOrDefault("SUPPLYGUARD_DOCUMENT_SCANNER", "development"));
        registry.add("supplyguard.documents.clamd-host", () -> System.getenv().getOrDefault("SUPPLYGUARD_CLAMD_HOST", "127.0.0.1"));
        registry.add("supplyguard.documents.clamd-port", () -> System.getenv().getOrDefault("SUPPLYGUARD_CLAMD_PORT", "3310"));
    }

    @BeforeEach
    void setup() throws Exception {
        when(decoder.decode(anyString())).thenAnswer(call -> {
            String subject = call.getArgument(0);
            return Jwt.withTokenValue(subject).header("alg", "RS256").issuer(ISSUER).subject(subject).build();
        });
        db.sql("INSERT INTO organizations(id, name) VALUES (:org,'Document test'), (:other,'Unrelated tenant')")
                .param("org", org).param("other", foreignOrg).update();
        var contactId = member(org, contact, "SUPPLIER");
        member(org, admin, "ADMIN");
        UUID reviewerId = member(org, reviewer, "REVIEWER");
        member(org, otherReviewer, "REVIEWER");
        member(org, procurement, "PROCUREMENT");
        member(foreignOrg, outsider, "ADMIN");
        db.sql("""
                INSERT INTO suppliers(id, organization_id, name, contact_email, country, status)
                VALUES (:id, :org, 'Contact supplier', 'contact@example.test', 'GB', 'ACTIVE'),
                       (:other, :org, 'Another supplier', 'other@example.test', 'GB', 'ACTIVE')
                """).param("id", supplier).param("other", otherSupplier).param("org", org).update();
        db.sql("INSERT INTO supplier_contacts(organization_id,supplier_id,user_id) VALUES (:org,:supplier,:user)")
                .param("org", org).param("supplier", supplier).param("user", contactId).update();
        var result = json(admin, base() + "/requirements", "POST", Map.of(
                "code", "INSURANCE", "name", "Insurance certificate", "description", "Current coverage",
                "mandatory", true, "enabled", true, "country", "GB", "reviewerId", reviewerId, "validityDays", 45));
        assertThat(result.statusCode()).as(result.body()).isEqualTo(201);
        requirement = UUID.fromString(JSON.readTree(result.body()).get("id").asText());
    }

    @Test
    void supplierCanUploadOnlyForTheirOwnContactRelationship() throws Exception {
        assertThat(init(contact, supplier, PDF).statusCode()).isEqualTo(201);
        assertThat(init(contact, otherSupplier, PDF).statusCode()).isEqualTo(404);
        assertThat(init(procurement, supplier, PDF).statusCode()).isEqualTo(403);
        assertThat(init(null, supplier, PDF).statusCode()).isEqualTo(401);
    }

    @Test
    void crossTenantAndUnassignedReviewerCannotReadPrivateEvidence() throws Exception {
        var upload = pending();
        assertThat(get(outsider, upload.detail()).statusCode()).isEqualTo(404);
        assertThat(get(outsider, upload.detail().replace(org.toString(), foreignOrg.toString())).statusCode()).isEqualTo(404);
        assertThat(get(otherReviewer, upload.detail()).statusCode()).isEqualTo(404);
        assertThat(get(otherReviewer, upload.content()).statusCode()).isEqualTo(404);
        assertThat(get(outsider, upload.content()).statusCode()).isEqualTo(404);
    }

    @Test
    void supplierCannotReviewTheirOwnDocuments() throws Exception {
        var upload = pending();
        assertThat(decide(contact, upload, "APPROVED").statusCode()).isEqualTo(403);
        assertThat(decide(otherReviewer, upload, "APPROVED").statusCode()).isEqualTo(404);
    }

    @Test
    void quarantineAndDownloadAuthorizationAreEnforced() throws Exception {
        var upload = initiate(PDF);
        assertThat(put(upload, PDF).statusCode()).isEqualTo(204);
        assertThat(get(reviewer, upload.content()).statusCode()).isEqualTo(403);
        assertThat(get(null, upload.content()).statusCode()).isEqualTo(401);
        assertThat(finish(upload).statusCode()).isEqualTo(200);
        assertThat(get(procurement, upload.content()).statusCode()).isEqualTo(403);
        var download = get(reviewer, upload.content());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment");
        assertThat(download.body().getBytes(StandardCharsets.US_ASCII)).isEqualTo(PDF);
    }

    @Test
    void misleadingFileSignatureAndChecksumAreRejected() throws Exception {
        byte[] invalid = "not a PDF".getBytes(StandardCharsets.US_ASCII);
        var invalidUpload = initiate(invalid);
        assertThat(put(invalidUpload, invalid).statusCode()).isEqualTo(422);
        assertThat(Files.exists(object(invalidUpload))).isFalse();
        assertThat(send(contact, invalidUpload.session(), "DELETE", null, null).get().statusCode()).isEqualTo(204);
        var good = initiate(PDF);
        byte[] tampered = PDF.clone();
        tampered[1] = 'X';
        assertThat(put(good, tampered).statusCode()).isEqualTo(422);
        assertThat(Files.exists(object(good))).isFalse();
    }

    @Test
    void oversizedInitiationAndStreamingUploadsAreRejected() throws Exception {
        var result = json(contact, uploadPath(supplier), "POST", Map.of("filename", "large.pdf",
                "sizeBytes", DocumentModels.MAX_BYTES + 1, "sha256", DocumentValidation.sha256(PDF)));
        assertThat(result.statusCode()).isEqualTo(400);
        var upload = initiate(PDF);
        byte[] tooLarge = new byte[DocumentModels.MAX_BYTES + 1];
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + upload.session()))
                .timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + contact)
                .header("Content-Type", "application/octet-stream");
        assertThat(http.send(request.expectContinue(true).PUT(HttpRequest.BodyPublishers.ofByteArray(tooLarge)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(413);
        assertThat(http.send(request.expectContinue(false).PUT(HttpRequest.BodyPublishers.ofInputStream(
                () -> new java.io.ByteArrayInputStream(tooLarge))).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(413);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "SUPPLYGUARD_DOCUMENT_SCANNER", matches = "clamd")
    void liveClamAvBlocksEicarUploadedThroughTheHttpWorkflow() throws Exception {
        String eicar = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";
        String eicarPdf = "%PDF-1.4\n"
                + "1 0 obj\n<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles [(eicar.txt) 3 0 R] >> >>\nendobj\n"
                + "2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n"
                + "3 0 obj\n<< /Type /Filespec /F (eicar.txt) /EF << /F 4 0 R >> >>\nendobj\n"
                + "4 0 obj\n<< /Type /EmbeddedFile /Length " + eicar.length() + " >>\nstream\n"
                + eicar + "\nendstream\nendobj\n%%EOF\n";
        byte[] infected = eicarPdf.getBytes(StandardCharsets.US_ASCII);
        var upload = initiate(infected);
        assertThat(put(upload, infected).statusCode()).isEqualTo(204);
        var finished = finish(upload);
        if (finished.statusCode() == 202) finished = waitForScan(upload);
        assertThat(finished.statusCode()).as(finished.body()).isEqualTo(200);
        var body = JSON.readTree(finished.body());
        assertThat(body.at("/document/current/state").asText()).isEqualTo("REJECTED");
        assertThat(body.at("/document/current/scanStatus").asText()).isEqualTo("BLOCKED");
        assertThat(Files.exists(object(upload))).isFalse();
        assertThat(get(null, upload.content()).statusCode()).isEqualTo(401);
        assertThat(get(contact, upload.content()).statusCode()).isEqualTo(403);
        assertThat(get(reviewer, upload.content()).statusCode()).isEqualTo(403);
        assertThat(get(outsider, upload.detail()).statusCode()).isEqualTo(404);
        assertThat(get(outsider, upload.content()).statusCode()).isEqualTo(404);
        assertThat(finish(upload).statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(get(contact, upload.detail()).body())
                .at("/document/current/scanStatus").asText()).isEqualTo("BLOCKED");
    }

    @Test
    void expiredSessionsCannotFinalizeAndCleanupRemovesOrphans() throws Exception {
        var upload = initiate(PDF);
        assertThat(put(upload, PDF).statusCode()).isEqualTo(204);
        db.sql("UPDATE document_upload_sessions SET expires_at = statement_timestamp() - interval '1 second' WHERE id = :id")
                .param("id", upload.sessionId()).update();
        assertThat(finish(upload).statusCode()).isEqualTo(410);
        assertThat(Files.exists(object(upload))).isTrue();
        workflow.cleanup();
        assertThat(Files.exists(object(upload))).isFalse();
        assertThat(JSON.readTree(get(contact, upload.detail()).body()).at("/document/current/state").asText()).isEqualTo("UPLOAD_EXPIRED");
    }

    @Test
    void duplicateFinalizationDoesNotDuplicateValidationAudit() throws Exception {
        var upload = pending();
        assertThat(finish(upload).statusCode()).isEqualTo(200);
        var count = db.sql("SELECT count(*) FROM document_audit_events WHERE version_id = :id AND action = 'VALIDATION_FINISHED'")
                .param("id", upload.version()).query(Long.class).single();
        assertThat(count).isEqualTo(1);
    }

    @Test
    void concurrentReviewersCannotRecordContradictoryDecisions() throws Exception {
        var upload = pending();
        var approve = send(reviewer, upload.decision(), "POST",
                "{\"decision\":\"APPROVED\",\"reason\":\"Verified\"}".getBytes(StandardCharsets.UTF_8), "application/json");
        var reject = send(reviewer, upload.decision(), "POST",
                "{\"decision\":\"REJECTED\",\"reason\":\"Incomplete\"}".getBytes(StandardCharsets.UTF_8), "application/json");
        assertThat(java.util.List.of(approve.join().statusCode(), reject.join().statusCode())).containsExactlyInAnyOrder(200, 409);
    }

    @Test
    void revisionsAndRevocationPreserveVersionAndDecisionHistory() throws Exception {
        var first = pending();
        assertThat(decide(reviewer, first, "CHANGES_REQUESTED").statusCode()).isEqualTo(200);
        var second = pending();
        assertThat(second.detail()).isEqualTo(first.detail());
        var revised = JSON.readTree(get(contact, second.detail()).body());
        assertThat(revised.at("/versions/1/state").asText()).isEqualTo("CHANGES_REQUESTED");
        assertThat(revised.at("/document/current/state").asText()).isEqualTo("PENDING_REVIEW");
        assertThat(revised.at("/document/coverage").asText()).isEqualTo("PENDING");
        assertThat(decide(reviewer, first, "APPROVED").statusCode()).isEqualTo(409);
        assertThat(decide(reviewer, second, "APPROVED").statusCode()).isEqualTo(200);
        assertThat(decide(admin, second, "REVOKED").statusCode()).isEqualTo(200);
        assertThat(get(reviewer, second.content()).statusCode()).isEqualTo(403);
        assertThat(get(reviewer, second.detail() + "/history").body()).contains("CHANGES_REQUESTED", "APPROVED", "REVOKED", "Decision reason");
    }

    @Test
    void expiredApprovalIsHistoricalAndCoverageBecomesExpired() throws Exception {
        var upload = pending();
        assertThat(decide(reviewer, upload, "APPROVED").statusCode()).isEqualTo(200);
        var before = JSON.readTree(get(procurement, base() + "/inventory?expiresIn=90").body());
        assertThat(before.get("total").asInt()).isEqualTo(1);
        db.sql("UPDATE document_versions SET expires_at = now() - interval '1 second' WHERE id = :id")
                .param("id", upload.version()).update();
        var coverage = JSON.readTree(get(procurement, base() + "/suppliers/" + supplier + "/coverage").body());
        assertThat(coverage.get(0).get("coverage").asText()).isEqualTo("EXPIRED");
        var expired = JSON.readTree(get(procurement, base() + "/inventory?expired=true").body());
        assertThat(expired.at("/items/0/current/state").asText()).isEqualTo("APPROVED");
        assertThat(expired.at("/items/0/coverage").asText()).isEqualTo("EXPIRED");
    }

    @Test
    void failedStorageOperationsLeaveAnUploadRecoverable() throws Exception {
        var upload = initiate(PDF);
        assertThat(put(upload, PDF).statusCode()).isEqualTo(204);
        Files.delete(object(upload));
        assertThat(finish(upload).statusCode()).isEqualTo(503);
        assertThat(get(contact, upload.detail()).body()).contains("UPLOADED");
        assertThat(put(upload, PDF).statusCode()).isEqualTo(204);
        assertThat(finish(upload).statusCode()).isEqualTo(200);
    }

    @Test
    void databaseFailureAfterStorageWriteLeavesPrivateBytesRecoverable() throws Exception {
        var upload = initiate(PDF);
        String hook = "fail_upload_" + upload.version().toString().replace("-", "");
        db.sql("""
                CREATE FUNCTION %s() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF NEW.version_id = '%s'::uuid AND NEW.action = 'BYTES_UPLOADED' THEN
                    RAISE EXCEPTION 'Controlled audit write failure';
                  END IF;
                  RETURN NEW;
                END $$
                """.formatted(hook, upload.version())).update();
        db.sql("CREATE TRIGGER " + hook + " BEFORE INSERT ON document_audit_events FOR EACH ROW EXECUTE FUNCTION " + hook + "()").update();
        try {
            assertThat(put(upload, PDF).statusCode()).isEqualTo(500);
            assertThat(Files.exists(object(upload))).isTrue();
            assertThat(JSON.readTree(get(contact, upload.detail()).body()).at("/document/current/state").asText()).isEqualTo("DRAFT");
            assertThat(get(contact, upload.content()).statusCode()).isEqualTo(403);
        } finally {
            db.sql("DROP TRIGGER " + hook + " ON document_audit_events").update();
            db.sql("DROP FUNCTION " + hook + "()").update();
        }
        assertThat(put(upload, PDF).statusCode()).isEqualTo(204);
        assertThat(finish(upload).statusCode()).isEqualTo(200);
    }

    @Test
    void administratorsCanUpdateRequirementsWithOptimisticVersioning() throws Exception {
        var requirements = JSON.readTree(get(admin, base() + "/requirements").body());
        var id = requirements.get(0).get("reviewerId").asText();
        var input = Map.of("code", "INSURANCE", "name", "Updated insurance", "description", "",
                "country", "GB", "mandatory", true, "enabled", true, "reviewerId", id, "version", 0);
        String path = base() + "/requirements/" + requirement;
        assertThat(json(procurement, path, "PUT", input).statusCode()).isEqualTo(403);
        assertThat(json(admin, path, "PUT", input).statusCode()).isEqualTo(200);
        assertThat(json(admin, path, "PUT", input).statusCode()).isEqualTo(409);
    }

    private UUID member(UUID workspace, String subject, String role) {
        var id = db.sql("INSERT INTO app_users(oidc_issuer,oidc_subject) VALUES (:issuer,:subject) RETURNING id")
                .param("issuer", ISSUER).param("subject", subject).query(UUID.class).single();
        db.sql("INSERT INTO memberships(organization_id,user_id,role) VALUES (:org,:id,:role)")
                .param("org", workspace).param("id", id).param("role", role).update();
        return id;
    }

    private String base() { return "/api/v1/documents/" + org; }
    private String uploadPath(UUID supplier) { return base() + "/suppliers/" + supplier + "/requirements/" + requirement + "/uploads"; }
    private Path object(Upload upload) { return DIR.resolve(upload.version() + ".object"); }

    private HttpResponse<String> init(String subject, UUID supplier, byte[] contents) throws Exception {
        return json(subject, uploadPath(supplier), "POST", Map.of("filename", "evidence.pdf", "sizeBytes", contents.length,
                "sha256", DocumentValidation.sha256(contents)));
    }

    private Upload initiate(byte[] contents) throws Exception {
        var response = init(contact, supplier, contents);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        JsonNode data = JSON.readTree(response.body());
        UUID sessionId = UUID.fromString(data.get("sessionId").asText());
        return new Upload(base() + "/uploads/" + sessionId, base() + "/inventory/" + data.get("documentId").asText(),
                sessionId, UUID.fromString(data.get("versionId").asText()));
    }

    private Upload pending() throws Exception {
        var upload = initiate(PDF);
        assertThat(put(upload, PDF).statusCode()).isEqualTo(204);
        var finished = finish(upload);
        if (finished.statusCode() == 202) finished = waitForScan(upload);
        assertThat(finished.statusCode()).as(finished.body()).isEqualTo(200);
        String expectedScan = System.getenv().getOrDefault("SUPPLYGUARD_DOCUMENT_SCANNER", "development").equals("clamd")
                ? "CLEAN" : "DEVELOPMENT_ONLY";
        assertThat(JSON.readTree(finished.body()).at("/document/current/scanStatus").asText()).isEqualTo(expectedScan);
        return upload;
    }

    private HttpResponse<String> put(Upload upload, byte[] bytes) throws Exception {
        return send(contact, upload.session(), "PUT", bytes, "application/octet-stream").get();
    }
    private HttpResponse<String> finish(Upload upload) throws Exception {
        return send(contact, upload.session() + "/finalize", "POST", null, null).get();
    }
    private HttpResponse<String> waitForScan(Upload upload) throws Exception {
        HttpResponse<String> result = null;
        for (int attempt = 0; attempt < 30; attempt++) {
            Thread.sleep(100);
            result = get(contact, upload.detail());
            if (!"VALIDATING".equals(JSON.readTree(result.body()).at("/document/current/state").asText())) return result;
        }
        return result;
    }
    private HttpResponse<String> decide(String actor, Upload upload, String decision) throws Exception {
        return json(actor, upload.decision(), "POST", Map.of("decision", decision, "reason", "Decision reason"));
    }
    private HttpResponse<String> get(String actor, String path) throws Exception {
        return send(actor, path, "GET", null, null).get();
    }
    private HttpResponse<String> json(String actor, String path, String method, Object body) throws Exception {
        return send(actor, path, method, JSON.writeValueAsBytes(body), "application/json").get();
    }
    private CompletableFuture<HttpResponse<String>> send(String actor, String path, String method, byte[] body, String type) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
        if (actor != null) request.header("Authorization", "Bearer " + actor);
        if (type != null) request.header("Content-Type", type);
        return http.sendAsync(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private record Upload(String session, String detail, UUID sessionId, UUID version) {
        String decision() { return detail + "/versions/" + version + "/decisions"; }
        String content() { return detail + "/versions/" + version + "/content"; }
    }
}
