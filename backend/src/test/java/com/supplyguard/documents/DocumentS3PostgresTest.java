package com.supplyguard.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "supplyguard.documents.storage=s3",
        "supplyguard.documents.scanner=clamd", "supplyguard.documents.clamd-host=127.0.0.1",
        "supplyguard.documents.cleanup-delay-ms=600000"
})
@ActiveProfiles("local-documents")
@EnabledIfEnvironmentVariable(named = "SUPPLYGUARD_TEST_S3_ENDPOINT", matches = ".+")
class DocumentS3PostgresTest {
    private static final String ISSUER = "http://localhost:8081/realms/supplyguard";
    private static final byte[] PDF = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
    private static final String EICAR = "X5O!P%@AP[4\\PZX54(P^)7CC)7}$EICAR-STANDARD-ANTIVIRUS-TEST-FILE!$H+H*";
    private static final byte[] EICAR_PDF = ("%PDF-1.4\n"
            + "1 0 obj\n<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles [(eicar.txt) 3 0 R] >> >>\nendobj\n"
            + "2 0 obj\n<< /Type /Pages /Kids [] /Count 0 >>\nendobj\n"
            + "3 0 obj\n<< /Type /Filespec /F (eicar.txt) /EF << /F 4 0 R >> >>\nendobj\n"
            + "4 0 obj\n<< /Type /EmbeddedFile /Length " + EICAR.length() + " >>\nstream\n"
            + EICAR + "\nendstream\nendobj\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID org = UUID.randomUUID();
    private final UUID foreignOrg = UUID.randomUUID();
    private final UUID supplier = UUID.randomUUID();
    private final String adminSubject = UUID.randomUUID().toString();
    private final String supplierSubject = UUID.randomUUID().toString();
    private final String reviewerSubject = UUID.randomUUID().toString();
    private final String foreignSubject = UUID.randomUUID().toString();
    private final java.util.List<UUID> objectKeys = new ArrayList<>();
    private UUID requirement;

    @Autowired private JdbcClient db;
    @LocalServerPort private int port;
    @MockitoBean private JwtDecoder decoder;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SUPPLYGUARD_TEST_DB_URL"));
        registry.add("supplyguard.documents.s3-endpoint", () -> System.getenv("SUPPLYGUARD_TEST_S3_ENDPOINT"));
        registry.add("supplyguard.documents.s3-bucket", () -> System.getenv("SUPPLYGUARD_DOCUMENT_S3_BUCKET"));
        registry.add("supplyguard.documents.s3-region", () -> System.getenv().getOrDefault("SUPPLYGUARD_DOCUMENT_S3_REGION", "us-east-1"));
        registry.add("supplyguard.documents.clamd-port", () -> System.getenv().getOrDefault("SUPPLYGUARD_CLAMD_PORT", "3310"));
    }

    @BeforeEach
    void setup() throws Exception {
        when(decoder.decode(anyString())).thenAnswer(call -> Jwt.withTokenValue(call.getArgument(0))
                .header("alg", "RS256").issuer(ISSUER).subject(call.getArgument(0)).build());
        db.sql("INSERT INTO organizations(id,name) VALUES (:org,'S3 verification'),(:foreign,'Foreign S3 verification')")
                .param("org", org).param("foreign", foreignOrg).update();
        member(org, adminSubject, "ADMIN");
        UUID contactId = member(org, supplierSubject, "SUPPLIER");
        UUID reviewerId = member(org, reviewerSubject, "REVIEWER");
        member(foreignOrg, foreignSubject, "ADMIN");
        db.sql("INSERT INTO suppliers(id,organization_id,name,contact_email,country,status) VALUES (:id,:org,'S3 test supplier',:email,'GB','ACTIVE')")
                .param("id", supplier).param("org", org).param("email", UUID.randomUUID() + "@example.test").update();
        db.sql("INSERT INTO supplier_contacts(organization_id,supplier_id,user_id) VALUES (:org,:supplier,:user)")
                .param("org", org).param("supplier", supplier).param("user", contactId).update();
        var created = json(adminSubject, base() + "/requirements", "POST", Map.of(
                "code", "S3_CERTIFICATE", "name", "S3 verification certificate", "description", "Disposable integration fixture",
                "mandatory", true, "enabled", true, "country", "GB", "reviewerId", reviewerId, "validityDays", 30));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        requirement = UUID.fromString(JSON.readTree(created.body()).get("id").asText());
    }

    @AfterEach
    void removeDisposableObjects() {
        try (S3Client client = signedClient()) {
            objectKeys.forEach(key -> client.deleteObject(r -> r.bucket(bucket()).key(key.toString())));
        }
    }

    @Test
    void cleanContentIsPrivateSignedChecksumVerifiedAndTenantScopedInS3() throws Exception {
        var first = upload(PDF, "certificate-v1.pdf");
        assertThat(send(supplierSubject, first.content(), "GET", null, null).statusCode()).isEqualTo(403);
        var finalized = finish(first);
        assertThat(finalized.statusCode()).as(finalized.body()).isEqualTo(200);
        JsonNode detail = JSON.readTree(finalized.body());
        assertThat(detail.at("/document/current/scanStatus").asText()).isEqualTo("CLEAN");
        assertThat(detail.at("/document/current/state").asText()).isEqualTo("PENDING_REVIEW");

        var authorized = sendBytes(supplierSubject, first.content(), "GET", null, null);
        assertThat(authorized.statusCode()).isEqualTo(200);
        assertThat(authorized.body()).isEqualTo(PDF);
        assertThat(send(null, first.content(), "GET", null, null).statusCode()).isEqualTo(401);
        assertThat(send(foreignSubject, first.detail(), "GET", null, null).statusCode()).isEqualTo(404);
        assertThat(send(foreignSubject, first.content(), "GET", null, null).statusCode()).isEqualTo(404);

        UUID firstKey = first.version();
        try (S3Client signed = signedClient()) {
            assertThat(signed.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket()).key(firstKey.toString()).build()).asByteArray())
                    .isEqualTo(PDF);
            assertThat(signed.headObject(HeadObjectRequest.builder().bucket(bucket()).key(firstKey.toString()).build()).contentLength())
                    .isEqualTo(PDF.length);
        }
        try (S3Client anonymous = anonymousClient()) {
            assertThatThrownBy(() -> anonymous.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket()).key(firstKey.toString()).build()))
                    .isInstanceOf(S3Exception.class).satisfies(error -> assertThat(((S3Exception) error).statusCode()).isEqualTo(403));
        }

        assertThat(json(reviewerSubject, first.decision(), "POST", Map.of("decision", "CHANGES_REQUESTED", "reason", "Test a new version"))
                .statusCode()).isEqualTo(200);
        var second = upload(PDF, "certificate-v2.pdf");
        JsonNode secondDetail = JSON.readTree(finish(second).body());
        assertThat(secondDetail.at("/document/current/number").asInt()).isEqualTo(2);
        assertThat(first.version()).isNotEqualTo(second.version());
        try (S3Client signed = signedClient()) {
            assertThat(signed.headObject(r -> r.bucket(bucket()).key(first.version().toString())).contentLength()).isEqualTo(PDF.length);
            assertThat(signed.headObject(r -> r.bucket(bucket()).key(second.version().toString())).contentLength()).isEqualTo(PDF.length);
        }
    }

    @Test
    void eicarIsDeletedFromS3AndNeverAvailableThroughAuthorizedOrForeignReads() throws Exception {
        var infected = upload(EICAR_PDF, "eicar-fixture.pdf");
        var finalized = finish(infected);
        assertThat(finalized.statusCode()).as(finalized.body()).isEqualTo(200);
        JsonNode detail = JSON.readTree(finalized.body());
        assertThat(detail.at("/document/current/state").asText()).isEqualTo("REJECTED");
        assertThat(detail.at("/document/current/scanStatus").asText()).isEqualTo("BLOCKED");
        assertThat(send(supplierSubject, infected.content(), "GET", null, null).statusCode()).isEqualTo(403);
        assertThat(send(reviewerSubject, infected.content(), "GET", null, null).statusCode()).isEqualTo(403);
        assertThat(send(foreignSubject, infected.content(), "GET", null, null).statusCode()).isEqualTo(404);
        try (S3Client signed = signedClient()) {
            assertThat(signed.headObject(r -> r.bucket(bucket()).key(infected.version().toString())).contentLength())
                    .isEqualTo(EICAR_PDF.length);
        }
        try (S3Client anonymous = anonymousClient()) {
            assertThatThrownBy(() -> anonymous.getObjectAsBytes(GetObjectRequest.builder().bucket(bucket())
                    .key(infected.version().toString()).build())).isInstanceOf(S3Exception.class)
                    .satisfies(error -> assertThat(((S3Exception) error).statusCode()).isEqualTo(403));
        }
    }

    @Test
    void tamperedUploadChecksumIsRejectedBeforeObjectBecomesReadable() throws Exception {
        byte[] altered = PDF.clone();
        altered[1] = 'X';
        var initialized = initialize(PDF, "checksum.pdf");
        assertThat(sendBytes(supplierSubject, initialized.session(), "PUT", altered, "application/octet-stream").statusCode()).isEqualTo(422);
        try (S3Client signed = signedClient()) {
            assertThatThrownBy(() -> signed.headObject(r -> r.bucket(bucket()).key(initialized.version().toString())))
                    .isInstanceOf(S3Exception.class).satisfies(error -> assertThat(((S3Exception) error).statusCode()).isEqualTo(404));
        }
    }

    @Test
    void isolatedGarageOutageFailsClosedAndRetryRecovers() throws Exception {
        String docker = System.getenv("SUPPLYGUARD_TEST_DOCKER_CLI");
        String project = System.getenv("SUPPLYGUARD_TEST_DOCKER_PROJECT");
        Assumptions.assumeTrue(docker != null && !docker.isBlank()
                && "supplyguard-m6-loadtest".equals(project));
        String garage = isolatedGarageContainer(docker, project);
        var pending = initialize(PDF, "outage-recovery.pdf");
        objectKeys.add(pending.version());
        runDocker(docker, "stop", "--time", "1", garage);
        try {
            var failed = sendBytes(supplierSubject, pending.session(), "PUT", PDF, "application/octet-stream");
            assertThat(failed.statusCode()).isEqualTo(503);
            assertThat(JSON.readTree(send(supplierSubject, pending.detail(), "GET", null, null).body())
                    .at("/document/current/state").asText()).isEqualTo("DRAFT");
        } finally {
            runDocker(docker, "start", garage);
        }
        awaitGarageHealthy(docker, garage);
        assertThat(sendBytes(supplierSubject, pending.session(), "PUT", PDF, "application/octet-stream").statusCode()).isEqualTo(204);
        JsonNode recovered = JSON.readTree(finish(pending).body());
        assertThat(recovered.at("/document/current/scanStatus").asText()).isEqualTo("CLEAN");
        assertThat(sendBytes(supplierSubject, pending.content(), "GET", null, null).body()).isEqualTo(PDF);
    }

    private Upload upload(byte[] bytes, String filename) throws Exception {
        var initialized = initialize(bytes, filename);
        objectKeys.add(initialized.version());
        assertThat(sendBytes(supplierSubject, initialized.session(), "PUT", bytes, "application/octet-stream").statusCode()).isEqualTo(204);
        return initialized;
    }

    private Upload initialize(byte[] bytes, String filename) throws Exception {
        var response = json(supplierSubject, uploadPath(), "POST", Map.of("filename", filename,
                "sizeBytes", bytes.length, "sha256", DocumentValidation.sha256(bytes)));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        JsonNode body = JSON.readTree(response.body());
        UUID session = UUID.fromString(body.get("sessionId").asText());
        UUID version = UUID.fromString(body.get("versionId").asText());
        String detail = base() + "/inventory/" + body.get("documentId").asText();
        return new Upload(base() + "/uploads/" + session, detail, session, version);
    }

    private HttpResponse<String> finish(Upload upload) throws Exception {
        return send(supplierSubject, upload.session() + "/finalize", "POST", null, null);
    }

    private UUID member(UUID workspace, String subject, String role) {
        UUID user = db.sql("INSERT INTO app_users(oidc_issuer,oidc_subject) VALUES (:issuer,:subject) RETURNING id")
                .param("issuer", ISSUER).param("subject", subject).query(UUID.class).single();
        db.sql("INSERT INTO memberships(organization_id,user_id,role) VALUES (:org,:user,:role)")
                .param("org", workspace).param("user", user).param("role", role).update();
        return user;
    }

    private String bucket() { return System.getenv("SUPPLYGUARD_DOCUMENT_S3_BUCKET"); }
    private String base() { return "/api/v1/documents/" + org; }
    private String uploadPath() { return base() + "/suppliers/" + supplier + "/requirements/" + requirement + "/uploads"; }

    private HttpResponse<String> json(String subject, String path, String method, Object body) throws Exception {
        return send(subject, path, method, JSON.writeValueAsBytes(body), "application/json");
    }

    private HttpResponse<String> send(String subject, String path, String method, byte[] body, String type) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(30));
        if (subject != null) request.header("Authorization", "Bearer " + subject);
        if (type != null) request.header("Content-Type", type);
        var publisher = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body);
        return http.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<byte[]> sendBytes(String subject, String path, String method, byte[] body, String type) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(30));
        if (subject != null) request.header("Authorization", "Bearer " + subject);
        if (type != null) request.header("Content-Type", type);
        var publisher = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body);
        return http.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private S3Client signedClient() {
        return S3Client.builder().endpointOverride(URI.create(System.getenv("SUPPLYGUARD_TEST_S3_ENDPOINT")))
                .region(Region.of(System.getenv().getOrDefault("SUPPLYGUARD_DOCUMENT_S3_REGION", "us-east-1")))
                .forcePathStyle(true).credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(
                        System.getenv("AWS_ACCESS_KEY_ID"), System.getenv("AWS_SECRET_ACCESS_KEY")))).build();
    }

    private S3Client anonymousClient() {
        return S3Client.builder().endpointOverride(URI.create(System.getenv("SUPPLYGUARD_TEST_S3_ENDPOINT")))
                .region(Region.of(System.getenv().getOrDefault("SUPPLYGUARD_DOCUMENT_S3_REGION", "us-east-1")))
                .forcePathStyle(true).credentialsProvider(AnonymousCredentialsProvider.create()).build();
    }

    private static void runDocker(String docker, String... args) throws Exception {
        var command = new ArrayList<String>();
        command.add(docker);
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        byte[] output = process.getInputStream().readAllBytes();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IllegalStateException("Timed out controlling only the isolated Garage container.");
        }
        if (process.exitValue() != 0) throw new IllegalStateException("Isolated Garage control command failed with exit "
                + process.exitValue() + ": " + new String(output, StandardCharsets.UTF_8).replaceAll("[\\r\\n]+", " "));
    }

    private static String isolatedGarageContainer(String docker, String project) throws Exception {
        var list = new ProcessBuilder(docker, "ps", "-q", "--filter", "label=com.docker.compose.project=" + project,
                "--filter", "label=com.docker.compose.service=garage").redirectErrorStream(true).start();
        String id = new String(list.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (!list.waitFor(30, TimeUnit.SECONDS) || list.exitValue() != 0 || id.isBlank() || id.contains("\n"))
            throw new IllegalStateException("Expected exactly one running Garage in the dedicated load-test project.");
        var inspect = new ProcessBuilder(docker, "inspect", "--format",
                "{{json .Config.Labels}}|{{.State.Status}}", id)
                .redirectErrorStream(true).start();
        String metadata = new String(inspect.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        String[] fields = metadata.split("\\|", 2);
        if (!inspect.waitFor(30, TimeUnit.SECONDS) || inspect.exitValue() != 0 || fields.length != 2
                || !project.equals(JSON.readTree(fields[0]).path("com.docker.compose.project").asText())
                || !"garage".equals(JSON.readTree(fields[0]).path("com.docker.compose.service").asText())
                || !"running".equals(fields[1]))
            throw new IllegalStateException("Garage container labels did not match the dedicated test project.");
        return id;
    }

    private static void awaitGarageHealthy(String docker, String garage) throws Exception {
        Instant deadline = Instant.now().plusSeconds(90);
        while (Instant.now().isBefore(deadline)) {
            var process = new ProcessBuilder(docker, "inspect", "--format", "{{.State.Health.Status}}",
                    garage).redirectErrorStream(true).start();
            String health = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            if (process.waitFor() == 0 && "healthy".equals(health)) return;
            Thread.sleep(1000);
        }
        throw new IllegalStateException("Isolated Garage did not become healthy after restart.");
    }

    private record Upload(String session, String detail, UUID sessionId, UUID version) {
        String content() { return detail + "/versions/" + version + "/content"; }
        String decision() { return detail + "/versions/" + version + "/decisions"; }
    }
}
