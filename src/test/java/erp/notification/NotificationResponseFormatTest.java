package erp.notification;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(locations = "classpath:test-auth.properties", properties = "NOTIFICATION_PUBLISHERS=test-publisher")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationResponseFormatTest {
    @LocalServerPort
    private int port;

    @Value("${JWT_SECRET}")
    private String secret;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private JdbcTemplate jdbc;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void returnsPageInsideData() throws Exception {
        JsonNode result = get("/api/v1/notifications", staffToken(), 200);
        assertThat(result.required("success").booleanValue()).isTrue();
        assertThat(result.required("error").isNull()).isTrue();
        assertThat(result.at("/data/content").isArray()).isTrue();
        assertThat(result.at("/data/totalElements").longValue()).isZero();
    }

    @Test
    void wrapsAuthenticationPermissionAndInputErrors() throws Exception {
        String token = staffToken();
        assertError(get("/api/v1/notifications", null, 401), "UNAUTHORIZED");
        assertError(get("/api/v1/notifications/admin", token, 403), "FORBIDDEN");
        assertError(get("/api/v1/notifications?page=-1", token, 400), "INVALID_REQUEST");
    }

    @Test
    void publishesWrappedSchemasInOpenApi() throws Exception {
        JsonNode spec = get("/v3/api-docs", null, 200);
        JsonNode responses = spec.get("paths").get("/api/v1/notifications").get("get").get("responses");
        assertResponseSchema(spec, responses.get("200"));
        assertResponseSchema(spec, responses.get("401"));
    }

    @Test
    void rejectsEmployeeEvenWhenSubjectIsAllowlisted() throws Exception {
        verifyEventAccess("test-publisher", "HQ_STAFF", 403);
    }

    @Test
    void rejectsPublisherOutsideAllowlist() throws Exception {
        verifyEventAccess("unknown-publisher", "NOTIFICATION_PUBLISHER", 403);
    }

    @Test
    void acceptsAllowlistedPublisherAndDeliversToRecipient() throws Exception {
        verifyEventAccess("test-publisher", "NOTIFICATION_PUBLISHER", 202);
    }

    private void verifyEventAccess(String subject, String role, int status) throws Exception {
        String eventId = UUID.randomUUID().toString();
        String recipient = UUID.randomUUID().toString();
        String body = """
                {"eventId":"%s","type":"PO_CONFIRMED","recipientEmployeeNumber":"%s",
                 "sourceType":"PO","sourceId":"%s","occurredAt":"2026-11-27T00:00:00Z"}
                """.formatted(eventId, recipient, eventId);
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/notifications/events"))
                .header("Authorization", "Bearer " + token(subject, role))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(status);
            var inbox = get("/api/v1/notifications", token(recipient, "HQ_STAFF"), 200).at("/data/content");
            if (status == 403) {
                assertError(mapper.readTree(response.body()), "FORBIDDEN");
                assertThat(inbox.size()).isZero();
            } else {
                assertThat(inbox.size()).isOne();
                assertThat(inbox.get(0).required("sourceId").asString()).isEqualTo(eventId);
            }
        } finally {
            jdbc.update("DELETE FROM notification_deliveries WHERE notification_id IN "
                    + "(SELECT id FROM notifications WHERE event_id = ?)", eventId);
            jdbc.update("DELETE FROM notifications WHERE event_id = ?", eventId);
        }
    }

    private void assertError(JsonNode result, String code) {
        assertThat(result.required("success").booleanValue()).isFalse();
        assertThat(result.required("data").isNull()).isTrue();
        assertThat(result.at("/error/code").asString()).isEqualTo(code);
        assertThat(result.at("/error/message").asString()).isNotBlank();
    }

    private JsonNode get(String path, String token, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(status);
        return mapper.readTree(response.body());
    }

    private String staffToken() throws Exception {
        return token(UUID.randomUUID().toString(), "BRANCH_STAFF");
    }

    private String token(String subject, String role) throws Exception {
        var claims = new JWTClaimsSet.Builder().subject(subject)
                .claim("role", role).claim("tokenType", "ACCESS")
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).build();
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS512), claims);
        jwt.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    private void assertResponseSchema(JsonNode spec, JsonNode response) {
        JsonNode media = response.required("content").properties().iterator().next().getValue();
        String ref = media.required("schema").required("$ref").asString();
        JsonNode properties = spec.at(ref.substring(1)).required("properties");
        assertThat(properties.has("success") && properties.has("data") && properties.has("error")).isTrue();
    }
}
