package com.supplyguard.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.io.DataInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "supplyguard.documents.storage=local",
        "supplyguard.documents.scanner=clamd", "supplyguard.documents.clamd-host=127.0.0.1",
        "supplyguard.documents.cleanup-delay-ms=600000"
})
@ActiveProfiles("local-documents")
@EnabledIfEnvironmentVariable(named = "SUPPLYGUARD_TEST_DB_URL", matches = ".+")
class DocumentScannerRecoveryPostgresTest {
    private static final String ISSUER = "http://localhost:8081/realms/supplyguard";
    private static final byte[] PDF = "%PDF-1.4\n%%EOF\n".getBytes(StandardCharsets.US_ASCII);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final UUID org = UUID.randomUUID();
    private static final UUID foreignOrg = UUID.randomUUID();
    private static final UUID supplier = UUID.randomUUID();
    private static final String adminSubject = UUID.randomUUID().toString();
    private static final String supplierSubject = UUID.randomUUID().toString();
    private static final String reviewerSubject = UUID.randomUUID().toString();
    private static final String foreignSubject = UUID.randomUUID().toString();
    private static final UUID directory = UUID.randomUUID();
    private static final Path storage = Path.of("target", "scanner-recovery", directory.toString()).toAbsolutePath();
    private static final int scannerPort = freePort();

    private final HttpClient http = HttpClient.newHttpClient();
    private UUID requirement;
    @Autowired private JdbcClient db;
    @LocalServerPort private int serverPort;
    @MockitoBean private JwtDecoder decoder;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SUPPLYGUARD_TEST_DB_URL"));
        registry.add("supplyguard.documents.directory", storage::toString);
        registry.add("supplyguard.documents.clamd-port", () -> scannerPort);
    }

    @BeforeEach
    void setup() throws Exception {
        when(decoder.decode(anyString())).thenAnswer(call -> {
            String subject = call.getArgument(0);
            return Jwt.withTokenValue(subject).header("alg", "RS256").issuer(ISSUER).subject(subject).build();
        });
        db.sql("INSERT INTO organizations(id,name) VALUES (:org,'Scanner recovery test'),(:foreign,'Foreign recovery test')")
                .param("org", org).param("foreign", foreignOrg).update();
        member(org, adminSubject, "ADMIN");
        UUID contactId = member(org, supplierSubject, "SUPPLIER");
        UUID reviewerId = member(org, reviewerSubject, "REVIEWER");
        member(foreignOrg, foreignSubject, "ADMIN");
        db.sql("INSERT INTO suppliers(id,organization_id,name,contact_email,country,status) VALUES (:id,:org,'Recovery fixture','scanner@example.test','GB','ACTIVE')")
                .param("id", supplier).param("org", org).update();
        db.sql("INSERT INTO supplier_contacts(organization_id,supplier_id,user_id) VALUES (:org,:supplier,:user)")
                .param("org", org).param("supplier", supplier).param("user", contactId).update();
        var created = json(adminSubject, base() + "/requirements", "POST", Map.of(
                "code", "SCANNER_RECOVERY", "name", "Scanner recovery certificate", "description", "Test-only evidence",
                "mandatory", true, "enabled", true, "country", "GB", "reviewerId", reviewerId, "validityDays", 30));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        requirement = UUID.fromString(JSON.readTree(created.body()).get("id").asText());
    }

    @Test
    void unavailableScannerKeepsUploadPrivateAndRecoveryRescansBeforeAccess() throws Exception {
        var initialized = json(supplierSubject, uploadPath(), "POST", Map.of("filename", "recovery.pdf",
                "sizeBytes", PDF.length, "sha256", DocumentValidation.sha256(PDF)));
        assertThat(initialized.statusCode()).as(initialized.body()).isEqualTo(201);
        JsonNode init = JSON.readTree(initialized.body());
        UUID session = UUID.fromString(init.get("sessionId").asText());
        UUID version = UUID.fromString(init.get("versionId").asText());
        String detail = base() + "/inventory/" + init.get("documentId").asText();
        String content = detail + "/versions/" + version + "/content";
        String sessionPath = base() + "/uploads/" + session;
        assertThat(send(supplierSubject, sessionPath, "PUT", PDF, "application/octet-stream").statusCode()).isEqualTo(204);

        var pending = send(supplierSubject, sessionPath + "/finalize", "POST", null, null);
        assertThat(pending.statusCode()).isEqualTo(202);
        assertThat(JSON.readTree(pending.body()).at("/document/current/state").asText()).isEqualTo("VALIDATING");
        assertThat(JSON.readTree(pending.body()).at("/document/current/scanStatus").asText()).isEqualTo("WAITING");
        assertThat(JSON.readTree(pending.body()).at("/document/current/canPreview").asBoolean()).isFalse();
        assertThat(send(supplierSubject, content, "GET", null, null).statusCode()).isEqualTo(403);

        try (var scanner = new ServerSocket(scannerPort, 1, InetAddress.getByName("127.0.0.1"))) {
            var responder = Thread.ofPlatform().start(() -> respondClean(scanner));
            var recovered = send(supplierSubject, sessionPath + "/finalize", "POST", null, null);
            responder.join(3000);
            assertThat(responder.isAlive()).isFalse();
            assertThat(recovered.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(recovered.body()).at("/document/current/state").asText()).isEqualTo("PENDING_REVIEW");
            assertThat(JSON.readTree(recovered.body()).at("/document/current/scanStatus").asText()).isEqualTo("CLEAN");
            assertThat(send(reviewerSubject, content, "GET", null, null).statusCode()).isEqualTo(200);
            var supplierDownload = send(supplierSubject, content, "GET", null, null);
            assertThat(supplierDownload.statusCode()).isEqualTo(200);
            assertThat(supplierDownload.body().getBytes(StandardCharsets.US_ASCII)).isEqualTo(PDF);
            assertThat(send(foreignSubject, detail, "GET", null, null).statusCode()).isEqualTo(404);
        }
    }

    private static void respondClean(ServerSocket scanner) {
        try (var client = scanner.accept()) {
            var input = new DataInputStream(client.getInputStream());
            byte[] command = input.readNBytes(10);
            if (!"zINSTREAM\0".equals(new String(command, StandardCharsets.US_ASCII))) throw new IllegalStateException("Unexpected scanner protocol");
            int length;
            while ((length = input.readInt()) > 0) input.readNBytes(length);
            client.getOutputStream().write("stream: OK\0".getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
        } catch (Exception exception) { throw new RuntimeException(exception); }
    }

    private static int freePort() {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) { return server.getLocalPort(); }
        catch (java.io.IOException exception) { throw new ExceptionInInitializerError(exception); }
    }

    private UUID member(UUID workspace, String subject, String role) {
        UUID user = db.sql("INSERT INTO app_users(oidc_issuer,oidc_subject) VALUES (:issuer,:subject) RETURNING id")
                .param("issuer", ISSUER).param("subject", subject).query(UUID.class).single();
        db.sql("INSERT INTO memberships(organization_id,user_id,role) VALUES (:org,:user,:role)")
                .param("org", workspace).param("user", user).param("role", role).update();
        return user;
    }

    private String base() { return "/api/v1/documents/" + org; }
    private String uploadPath() { return base() + "/suppliers/" + supplier + "/requirements/" + requirement + "/uploads"; }
    private HttpResponse<String> json(String subject, String path, String method, Object body) throws Exception {
        return send(subject, path, method, JSON.writeValueAsBytes(body), "application/json");
    }
    private HttpResponse<String> send(String subject, String path, String method, byte[] body, String type) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + serverPort + path)).timeout(Duration.ofSeconds(15));
        if (subject != null) request.header("Authorization", "Bearer " + subject);
        if (type != null) request.header("Content-Type", type);
        var publisher = body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body);
        return http.send(request.method(method, publisher).build(), HttpResponse.BodyHandlers.ofString());
    }
}
