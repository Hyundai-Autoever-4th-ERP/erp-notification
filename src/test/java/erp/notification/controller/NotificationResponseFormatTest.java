package erp.notification.controller;

import erp.notification.config.LocalPublisherPeers;
import erp.notification.config.TestAccessTokens;
import org.springframework.context.annotation.Import;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "NOTIFICATION_PUBLISHERS=erp-procurement")
@Import(LocalPublisherPeers.class)
@SpringBootTest(properties = "GATEWAY_PEER=127.0.0.1", webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationResponseFormatTest {
    @LocalServerPort
    private int port;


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
        assertError(get("/api/v1/notifications", "unknown", 401), "UNAUTHORIZED");
        assertError(get("/api/v1/notifications/admin", token, 403), "FORBIDDEN");
        assertError(get("/api/v1/notifications?page=-1", token, 400), "INVALID_REQUEST");
    }

    @Test
    void publishesWrappedSchemasInOpenApi() throws Exception {
        JsonNode spec = get("/v3/api-docs", null, 200);
        for (String path : List.of("/api/v1/notifications", "/api/v1/notifications/admin")) {
            JsonNode operation = spec.required("paths").required(path).required("get");
            JsonNode responses = operation.required("responses");
            JsonNode pageResponse = assertResponseSchema(spec, responses.required("200"), "ApiResultNotificationPage");
            assertThat(pageResponse.at("/data/$ref").asString()).isEqualTo("#/components/schemas/NotificationPage");
            assertResponseSchema(spec, responses.required("401"), "ApiResult");

            JsonNode page = parameter(operation, "page").required("schema");
            assertThat(page.required("minimum").asInt()).isZero();
            assertThat(page.required("default").asInt()).isZero();
            JsonNode size = parameter(operation, "size").required("schema");
            assertThat(size.required("minimum").asInt()).isOne();
            assertThat(size.required("maximum").asInt()).isEqualTo(100);
            assertThat(size.required("default").asInt()).isEqualTo(20);
            JsonNode cursor = parameter(operation, "cursor");
            assertThat(cursor.required("description").asString()).contains("nextCursor", "0");
            assertThat(cursor.at("/schema/type").asString()).isEqualTo("integer");
            assertThat(cursor.at("/schema/format").asString()).isEqualTo("int64");
            assertThat(cursor.at("/schema/minimum").asInt()).isOne();
        }
        JsonNode nextCursor = spec.at("/components/schemas/NotificationPage/properties/nextCursor");
        assertThat(nextCursor.required("type").valueStream().map(JsonNode::asString).toList())
                .containsExactlyInAnyOrder("string", "null");
        assertThat(nextCursor.required("description").asString()).contains("null");
    }

    @Test
    void publishesSseAsTextWithReadyAndChangedExamples() throws Exception {
        JsonNode spec = get("/v3/api-docs", null, 200);
        JsonNode stream = spec.required("paths").required("/api/v1/notifications/stream").required("get");
        assertThat(stream.required("description").asString()).contains("ready", "changed", "25초", "Swagger UI");
        assertResponseSchema(spec, stream.at("/responses/401"), "ApiResult");
        assertResponseSchema(spec, stream.at("/responses/403"), "ApiResult");
        var content = stream.at("/responses/200/content");
        assertThat(content.size()).isOne();
        var events = content.required("text/event-stream");
        assertThat(events.at("/schema/type").asString()).isEqualTo("string");
        assertThat(events.required("schema").has("$ref")).isFalse();
        assertThat(events.at("/examples/sync/value").asString())
                .isEqualTo("event:ready\ndata:sync\n\nevent:changed\ndata:sync\n\n");
    }

    @Test
    void rejectsEmployeeEvenWhenSubjectIsAllowlisted() throws Exception {
        verifyEventAccess("erp-procurement", "HQ_STAFF", 403);
    }

    @Test
    void rejectsPublisherOutsideAllowlist() throws Exception {
        verifyEventAccess("erp-inventory", "NOTIFICATION_PUBLISHER", 403);
    }

    @Test
    void acceptsAllowlistedPublisherAndDeliversToRecipient() throws Exception {
        verifyEventAccess("erp-procurement", "NOTIFICATION_PUBLISHER", 202);
    }

    @Test
    void rejectsSalesEventFromProcurement() throws Exception {
        verifyEventAccess("erp-procurement", "NOTIFICATION_PUBLISHER", 403, "SO_APPROVED", "SO");
    }

    private void verifyEventAccess(String subject, String role, int status) throws Exception {
        verifyEventAccess(subject, role, status, "PO_CONFIRMED", "PO");
    }

    private void verifyEventAccess(String subject, String role, int status, String type, String source) throws Exception {
        String eventId = UUID.randomUUID().toString();
        String recipient = UUID.randomUUID().toString();
        String body = """
                {"eventId":"%s","type":"%s","recipientEmployeeNumber":"%s",
                 "sourceType":"%s","sourceId":"%s","occurredAt":"2026-11-27T00:00:00Z"}
                """.formatted(eventId, type, recipient, source, eventId);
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
            jdbc.update("DELETE FROM notification_inbox_versions WHERE recipient_employee_number = ?", recipient);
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

    private String token(String subject, String role) {
        return TestAccessTokens.issue(subject, role, 60);
    }

    private JsonNode parameter(JsonNode operation, String name) {
        return operation.required("parameters").valueStream()
                .filter(param -> param.path("name").asString().equals(name))
                .findFirst().orElseThrow();
    }

    private JsonNode assertResponseSchema(JsonNode spec, JsonNode response, String schemaName) {
        JsonNode content = response.required("content");
        assertThat(content.size()).isOne();
        JsonNode media = content.required("application/json");
        String ref = media.required("schema").required("$ref").asString();
        assertThat(ref).isEqualTo("#/components/schemas/" + schemaName);
        JsonNode properties = spec.at(ref.substring(1)).required("properties");
        assertThat(properties.has("success") && properties.has("data") && properties.has("error")).isTrue();
        return properties;
    }
}
