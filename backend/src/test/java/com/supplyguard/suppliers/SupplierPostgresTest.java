package com.supplyguard.suppliers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
@EnabledIfEnvironmentVariable(named = "SUPPLYGUARD_TEST_DB_URL", matches = ".+")
class SupplierPostgresTest {
    private static final String ISSUER = "http://localhost:8081/realms/supplyguard";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID firstOrg = UUID.randomUUID();
    private final UUID otherOrg = UUID.randomUUID();
    private final String procurement = UUID.randomUUID().toString();
    private final String reviewer = UUID.randomUUID().toString();
    private final String other = UUID.randomUUID().toString();
    private final String contact = UUID.randomUUID().toString();
    private final String unverified = UUID.randomUUID().toString();

    @LocalServerPort private int port;
    @Autowired private JdbcClient db;
    @MockitoBean private JwtDecoder decoder;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("SUPPLYGUARD_TEST_DB_URL"));
    }

    @BeforeEach
    void setup() {
        db.sql("INSERT INTO organizations (id, name) VALUES (:first, 'First'), (:other, 'Other')")
                .param("first", firstOrg).param("other", otherOrg).update();
        member(firstOrg, procurement, "PROCUREMENT");
        member(firstOrg, reviewer, "REVIEWER");
        member(otherOrg, other, "PROCUREMENT");
        when(decoder.decode(anyString())).thenAnswer(call -> {
            String subject = call.getArgument(0);
            return Jwt.withTokenValue(subject).header("alg", "RS256").issuer(ISSUER).subject(subject)
                    .claim("email", subject.equals(contact) || subject.equals(unverified)
                            ? "contact@example.test" : "other@example.test")
                    .claim("email_verified", !subject.equals(unverified)).build();
        });
    }

    @Test
    void procurementCanCreateAndRetrievePersistedSupplier() throws Exception {
        var result = create(procurement, firstOrg, "Harbor");
        assertThat(result.statusCode()).isEqualTo(201);
        var supplier = JSON.readTree(result.body());
        assertThat(get(procurement, path(firstOrg) + "/" + supplier.get("id").asText()).body()).isEqualTo(result.body());
        assertThat(supplier.get("version").asLong()).isZero();
        assertThat(auditCount("SUPPLIER_CREATED")).isEqualTo(1);
    }

    @Test
    void anonymousRequestsAreRejected() throws Exception {
        assertThat(get(null, path(firstOrg)).statusCode()).isEqualTo(401);
    }

    @Test
    void reviewerCanReadButCannotWrite() throws Exception {
        assertThat(get(reviewer, path(firstOrg)).statusCode()).isEqualTo(200);
        assertThat(create(reviewer, firstOrg, "Review").statusCode()).isEqualTo(403);
        String supplier = path(firstOrg) + "/" + createId(procurement, firstOrg, "Harbor");
        assertThat(send(reviewer, supplier + "/invitations", "POST", null).statusCode()).isEqualTo(403);
    }

    @Test
    void crossTenantAccessIsDeniedAcrossReadsAndMutations() throws Exception {
        String id = createId(procurement, firstOrg, "Private");
        assertThat(get(other, path(firstOrg)).statusCode()).isEqualTo(404);
        assertThat(get(other, path(firstOrg) + "/" + id).statusCode()).isEqualTo(404);
        assertThat(get(other, path(otherOrg) + "/" + id).statusCode()).isEqualTo(404);
        assertThat(send(other, path(firstOrg) + "/" + id, "PUT", update("Intruder", "ACTIVE", 0)).statusCode()).isEqualTo(404);
        assertThat(send(other, path(otherOrg) + "/" + id + "/invitations", "POST", null).statusCode()).isEqualTo(404);
        assertThat(auditCount("SUPPLIER_UPDATED")).isZero();
    }

    @Test
    void duplicateNamesAreCaseInsensitiveAndScopedToWorkspace() throws Exception {
        createId(procurement, firstOrg, "Atlas");
        var duplicate = create(procurement, firstOrg, " atlas ");
        assertThat(duplicate.statusCode()).isEqualTo(409);
        assertThat(JSON.readTree(duplicate.body()).get("code").asText()).isEqualTo("DUPLICATE_SUPPLIER");
        assertThat(create(other, otherOrg, "Atlas").statusCode()).isEqualTo(201);
    }

    @Test
    void invalidBodiesAndParametersReturnProblems() throws Exception {
        var bad = send(procurement, path(firstOrg), "POST",
                "{\"name\":\"\",\"contactEmail\":\"bad email\",\"country\":\"us\"}");
        assertThat(bad.statusCode()).isEqualTo(400);
        assertThat(JSON.readTree(bad.body()).get("fields").size()).isEqualTo(3);
        assertThat(get(procurement, path(firstOrg) + "?size=101").statusCode()).isEqualTo(400);
        assertThat(get(procurement, path(firstOrg) + "?sort=bad").statusCode()).isEqualTo(400);
        assertThat(send(procurement, path(firstOrg), "POST", "{").statusCode()).isEqualTo(400);
    }

    @Test
    void concurrentUpdatesCommitOneVersionAndOneAuditEvent() throws Exception {
        String path = path(firstOrg) + "/" + createId(procurement, firstOrg, "Original");
        var a = async(procurement, path, "PUT", update("First update", "ACTIVE", 0));
        var b = async(procurement, path, "PUT", update("Second update", "INACTIVE", 0));
        assertThat(java.util.List.of(a.join().statusCode(), b.join().statusCode())).containsExactlyInAnyOrder(200, 409);
        assertThat(JSON.readTree(get(procurement, path).body()).get("version").asLong()).isEqualTo(1);
        assertThat(auditCount("SUPPLIER_UPDATED")).isEqualTo(1);
    }

    @Test
    void paginationSearchSortAndStatusFilterUseDatabaseRows() throws Exception {
        createId(procurement, firstOrg, "Cedar Steel");
        createId(procurement, firstOrg, "Atlas Steel");
        String inactive = createId(procurement, firstOrg, "Birch Steel");
        send(procurement, path(firstOrg) + "/" + inactive, "PUT", update("Birch Steel", "INACTIVE", 0));
        createId(other, otherOrg, "Other Steel");
        var page = JSON.readTree(get(procurement, path(firstOrg) + "?search=STEEL&status=ACTIVE&page=1&size=1").body());
        assertThat(page.get("total").asInt()).isEqualTo(2);
        assertThat(page.get("items").get(0).get("name").asText()).isEqualTo("Cedar Steel");
        var updated = JSON.readTree(get(procurement, path(firstOrg) + "?sort=UPDATED&size=1").body());
        assertThat(updated.get("items").get(0).get("id").asText()).isEqualTo(inactive);
        assertThat(JSON.readTree(get(procurement, path(firstOrg) + "?search=%25").body()).get("total").asInt()).isZero();
    }

    @Test
    void invitationRequiresVerifiedRecipientAndCanOnlyBeConsumedOnce() throws Exception {
        String supplier = createId(procurement, firstOrg, "Invited");
        var invitation = invite(supplier);
        String body = acceptBody(invitation);
        assertThat(send(unverified, "/api/invitations/accept", "POST", body).statusCode()).isEqualTo(403);
        assertThat(send(other, "/api/invitations/accept", "POST", body).statusCode()).isEqualTo(404);
        var a = async(contact, "/api/invitations/accept", "POST", body);
        var b = async(contact, "/api/invitations/accept", "POST", body);
        assertThat(java.util.List.of(a.join().statusCode(), b.join().statusCode())).containsExactlyInAnyOrder(204, 404);
        assertThat(auditCount("INVITATION_ACCEPTED")).isEqualTo(1);
        assertThat(get(contact, path(firstOrg)).statusCode()).isEqualTo(403);
        assertThat(db.sql("SELECT count(*) FROM supplier_contacts WHERE supplier_id = :id")
                .param("id", UUID.fromString(supplier)).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void expiredInvitationIsRejected() throws Exception {
        String supplier = createId(procurement, firstOrg, "Expired");
        var invitation = invite(supplier);
        db.sql("""
                UPDATE supplier_invitations SET created_at = now() - interval '2 hours', expires_at = now() - interval '1 hour'
                WHERE id = :id
                """).param("id", UUID.fromString(invitation.get("invitation").get("id").asText())).update();
        assertThat(send(contact, "/api/invitations/accept", "POST", acceptBody(invitation)).statusCode()).isEqualTo(404);
        assertThat(auditCount("INVITATION_ACCEPTED")).isZero();
    }

    @Test
    void migrationsPreserveIdentitySchemaAndProtectTenantForeignKeys() throws Exception {
        assertThat(db.sql("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank")
                .query(String.class).list()).contains("1", "2");
        UUID supplier = UUID.fromString(createId(procurement, firstOrg, "Foreign key test"));
        assertThatThrownBy(() -> db.sql("""
                INSERT INTO supplier_contacts (organization_id, supplier_id, user_id)
                SELECT :org, :supplier, id FROM app_users WHERE oidc_subject = :subject
                """).param("org", otherOrg).param("supplier", supplier).param("subject", other).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void member(UUID org, String subject, String role) {
        UUID user = db.sql("INSERT INTO app_users (oidc_issuer, oidc_subject) VALUES (:issuer, :subject) RETURNING id")
                .param("issuer", ISSUER).param("subject", subject).query(UUID.class).single();
        db.sql("INSERT INTO memberships (organization_id, user_id, role) VALUES (:org, :user, :role)")
                .param("org", org).param("user", user).param("role", role).update();
    }

    private long auditCount(String type) {
        return db.sql("SELECT count(*) FROM supplier_audit_events WHERE organization_id = :org AND event_type = :type")
                .param("org", firstOrg).param("type", type).query(Long.class).single();
    }

    private String createId(String token, UUID org, String name) throws Exception {
        var response = create(token, org, name);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        return JSON.readTree(response.body()).get("id").asText();
    }

    private HttpResponse<String> create(String token, UUID org, String name) throws Exception {
        return send(token, path(org), "POST", JSON.writeValueAsString(Map.of(
                "name", name, "contactEmail", "contact@example.test", "country", "GB")));
    }

    private String update(String name, String status, long version) {
        return JSON.writeValueAsString(Map.of("name", name, "contactEmail", "contact@example.test",
                "status", status, "country", "GB", "version", version));
    }

    private JsonNode invite(String id) throws Exception {
        var response = send(procurement, path(firstOrg) + "/" + id + "/invitations", "POST", null);
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        return JSON.readTree(response.body());
    }

    private static String acceptBody(JsonNode invitation) {
        String url = invitation.get("localEmailPreview").get("acceptanceUrl").asText();
        return JSON.writeValueAsString(Map.of("token", URI.create(url).getFragment()));
    }

    private static String path(UUID org) { return "/api/organizations/" + org + "/suppliers"; }

    private HttpResponse<String> get(String token, String path) throws Exception { return send(token, path, "GET", null); }

    private HttpResponse<String> send(String token, String path, String method, String body) throws Exception {
        return async(token, path, method, body).get();
    }

    private CompletableFuture<HttpResponse<String>> async(String token, String path, String method, String body) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        return http.sendAsync(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
