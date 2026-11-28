package com.supplyguard.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1",
        "supplyguard.frontend-origin=http://localhost:5173",
        "spring.flyway.enabled=false",
        "supplyguard.operations.worker-ms=600000",
        "supplyguard.operations.monitor-ms=600000",
        "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
})
class SessionSecurityTest {
    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    // Exercise the real filter chain and HTTP routing with a test-controlled decoder.
    @MockitoBean
    private JwtDecoder decoder;

    @MockitoBean
    private JdbcClient jdbcClient;

    @MockitoBean
    private PlatformTransactionManager transactionManager;

    @Test
    void healthIsPublic() throws Exception {
        assertThat(get("/actuator/health", null).statusCode()).isEqualTo(200);
    }

    @Test
    void sessionRequiresBearerAuthentication() throws Exception {
        assertThat(get("/api/session", null).statusCode()).isEqualTo(401);
        assertThat(get("/error", null).statusCode()).isEqualTo(401);
    }

    @Test
    void sessionReturnsTheAuthenticatedSubjectAndUnlistedRoutesStayClosed() throws Exception {
        String token = "test-token";
        when(decoder.decode(token)).thenReturn(Jwt.withTokenValue(token)
                .header("alg", "RS256")
                .subject("test-subject")
                .build());

        var session = get("/api/session", token);
        assertThat(session.statusCode()).isEqualTo(200);
        assertThat(session.body()).isEqualTo("{\"subject\":\"test-subject\"}");
        assertThat(get("/api/suppliers", token).statusCode()).isEqualTo(403);
    }

    @Test
    void frontendCanPreflightABearerRequestWithoutCredentials() throws Exception {
        var response = preflight("http://localhost:5173");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:5173");
        assertThat(response.headers().firstValue("Access-Control-Allow-Headers")).contains("Authorization");
        assertThat(response.headers().firstValue("Access-Control-Allow-Credentials")).isEmpty();
    }

    @Test
    void unrelatedOriginCannotPreflightTheSessionEndpoint() throws Exception {
        var response = preflight("http://localhost:5174");
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    private HttpResponse<String> preflight(String origin) throws Exception {
        var request = requestTo("/api/session")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "Authorization");
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String bearer) throws Exception {
        var request = requestTo(path);
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder requestTo(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }
}
