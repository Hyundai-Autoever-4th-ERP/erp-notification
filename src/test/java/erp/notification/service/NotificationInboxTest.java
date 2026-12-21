package erp.notification.service;

import erp.notification.config.LocalPublisherPeers;
import erp.notification.config.TestAccessTokens;
import org.springframework.context.annotation.Import;
import erp.notification.domain.EventType;
import erp.notification.dto.NotificationEvent;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@TestPropertySource(properties = "NOTIFICATION_PUBLISHERS=erp-procurement")
@Import(LocalPublisherPeers.class)
@SpringBootTest(properties = "GATEWAY_PEER=127.0.0.1", webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class NotificationInboxTest {
    private static final String INBOX = "/api/v1/notifications";
    private static final String STREAM = INBOX + "/stream";
    private static final String TIME = "2026-12-15T12:00:00.123456+09:00";
    private final String employee = UUID.randomUUID().toString();
    private final String other = UUID.randomUUID().toString();
    private final String token = TestAccessTokens.issue(employee, "BRANCH_STAFF", 120);
    private final HttpClient client = HttpClient.newHttpClient();

    @LocalServerPort int port;
    @Autowired NotificationService service;
    @Autowired NotificationStreams streams;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        client.close();
        jdbc.update("DELETE FROM notification_deliveries WHERE notification_id IN "
                + "(SELECT id FROM notifications WHERE recipient_employee_number IN (?, ?))", employee, other);
        jdbc.update("DELETE FROM notifications WHERE recipient_employee_number IN (?, ?)", employee, other);
        jdbc.update("DELETE FROM notification_inbox_versions WHERE recipient_employee_number IN (?, ?)", employee, other);
    }

    @Test
    void unreadCursorSurvivesReadAndNewArrivalWithTiedTimestamps() throws Exception {
        service.accept(event(employee, "A"));
        service.accept(event(employee, "B"));
        service.accept(event(employee, "C"));
        String path = INBOX + "?read=false&size=2";
        var first = get(path, token, 200).get("data");
        assertThat(first.at("/content/0/sourceId").asString()).isEqualTo("C");
        assertThat(first.at("/content/1/sourceId").asString()).isEqualTo("B");
        assertThat(first.get("totalPages").asLong()).isEqualTo(2);
        String cursor = first.get("nextCursor").asString();
        assertThat(get(path + "&page=1", token, 200).at("/data/content/0/sourceId").asString()).isEqualTo("A");

        service.markRead(Long.parseLong(cursor), employee);
        assertThat(get(path + "&page=1", token, 200).at("/data/content").size()).isZero();
        assertThat(get(path + "&cursor=" + cursor, token, 200).at("/data/content/0/sourceId").asString())
                .isEqualTo("A");
        service.accept(event(employee, "D"));
        service.accept(event(employee, "E"));
        var next = get(path + "&cursor=" + cursor, token, 200).get("data");
        assertThat(next.at("/content/0/sourceId").asString()).isEqualTo("A");
        assertThat(next.get("content").size()).isOne();
        assertThat(next.get("nextCursor").isNull()).isTrue();
        assertThat(next.get("totalElements").asLong()).isEqualTo(4);
        get(path + "&cursor=" + cursor, TestAccessTokens.issue(other, "HQ_STAFF", 60), 400);
        get(path + "&page=1&cursor=" + cursor, token, 400);
        get(path + "&cursor=-1", token, 400);
        get(path + "&cursor=bad", token, 400);
    }

    @Test
    void adminCursorPreservesFilters() throws Exception {
        String admin = TestAccessTokens.issue(other, "ADMIN", 120);
        service.accept(event(employee, "A"));
        service.accept(event(other, "private"));
        service.accept(event(employee, "B"));
        String path = INBOX + "/admin?recipientEmployeeNumber=" + employee + "&type=SO_APPROVED&size=1";
        var first = get(path, admin, 200).get("data");
        assertThat(first.get("totalElements").asLong()).isEqualTo(2);
        String cursor = first.get("nextCursor").asString();
        assertThat(get(path + "&cursor=" + cursor, admin, 200).at("/data/content/0/sourceId").asString())
                .isEqualTo("A");
        get(path, token, 403);
    }

    @Test
    void timestampSupportsMicrosecondsAndRejectsExcessPrecision() throws Exception {
        String id = UUID.randomUUID().toString();
        assertThat(post(id, TIME)).isEqualTo(202);
        assertThat(post(id, "2026-12-15T03:00:00.123456Z")).isEqualTo(202);
        assertThat(post(id, "2026-12-15T03:00:00.123457Z")).isEqualTo(409);
        assertThat(post(id, "2026-12-15T03:00:00.123456789Z")).isEqualTo(400);
        assertThat(post(id, "2026-12-15T03:00:00")).isEqualTo(400);
        assertThat(version()).isEqualTo(1);
    }

    @Test
    void emitsOnlyCommittedInboxChanges(@Autowired PlatformTransactionManager transactions,
                                        @Autowired MeterRegistry metrics) {
        var timer = metrics.get("erp.notification.delivery").timer();
        long before = timer.count();
        var source = event(employee, "A");
        var transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> {
            service.accept(source);
            status.setRollbackOnly();
        });
        assertThat(version()).isZero();
        assertThat(timer.count()).isEqualTo(before);
        service.accept(source);
        service.accept(source);
        assertThat(timer.count()).isEqualTo(before + 1);
        assertThat(version()).isOne();
        long id = service.list(employee, null, null, 0, 20, null).content().getFirst().id();
        service.markRead(id, employee);
        service.markRead(id, employee);
        assertThat(version()).isEqualTo(2);
    }

    @Test
    @Timeout(10)
    void concurrentReadersSeeTheSameTimestampAndRetryDoesNotRewriteTheRow() throws Exception {
        service.accept(event(employee, "concurrent"));
        long id = service.list(employee, null, null, 0, 20, null).content().getFirst().id();
        var start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = IntStream.range(0, 8).mapToObj(i -> workers.submit(() -> {
                start.await();
                return service.markRead(id, employee).readAt();
            })).toList();
            start.countDown();
            var first = requests.getFirst().get();
            assertThat(first).isNotNull();
            for (var request : requests) {
                assertThat(request.get()).isEqualTo(first);
            }
            String row = "SELECT xmin::text FROM notifications WHERE id = ?";
            var writtenBy = jdbc.queryForObject(row, String.class, id);
            assertThat(service.markRead(id, employee).readAt()).isEqualTo(first);
            assertThat(jdbc.queryForObject(row, String.class, id)).isEqualTo(writtenBy);
        }
        assertThat(version()).isEqualTo(2);
        var foreign = request(INBOX + "/" + id + "/read", TestAccessTokens.issue(other, "HQ_STAFF", 60))
                .method("PATCH", HttpRequest.BodyPublishers.noBody()).build();
        assertThat(client.send(foreign, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(404);
    }

    @Test
    void adminListingHasAnIndexForOrderingAcrossRecipients() {
        String index = jdbc.queryForObject("SELECT pg_get_indexdef(indexrelid) FROM pg_index "
                + "WHERE indexrelid = 'notifications_admin_order'::regclass AND indisvalid AND indisready",
                String.class);
        assertThat(index).contains("(created_at DESC, id DESC)");
    }

    @Test
    void streamRequiresEmployeeAccess() throws Exception {
        get(STREAM, null, 401);
        get(STREAM, TestAccessTokens.issue(employee, "BRANCH_STAFF", -1), 401);
        get(STREAM, TestAccessTokens.issue("erp-procurement", "NOTIFICATION_PUBLISHER", 30), 403);
    }

    @Test
    @Timeout(15)
    void streamSignalsOnlyOwnChangesAndClosesAtExpiry(@Autowired MeterRegistry metrics) throws Exception {
        var sent = metrics.get("erp.sse.changed").tag("result", "success").counter();
        var delay = metrics.get("erp.sse.change.delay").timer();
        double sentBefore = sent.count();
        long recordedBefore = delay.count();
        int existing = streams.subscriberCount();
        var active = stream(5);
        assertThat(active.statusCode()).isEqualTo(200);
        assertThat(active.headers().firstValue("X-Accel-Buffering")).contains("no");
        assertThat(active.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        try (var lines = active.body()) {
            var iterator = lines.iterator();
            assertThat(iterator.next()).isEqualTo("event:ready");
            assertThat(iterator.next()).isEqualTo("data:sync");
            assertThat(iterator.next()).isEmpty();
            service.accept(event(other, "foreign"));
            streams.poll();
            // 다른 슬롯이 동일한 DB에 기록한 경우도 연결을 맺은 프로세스가 감지해야 한다.
            jdbc.update("""
                    INSERT INTO notifications (event_id, recipient_employee_number, event_type,
                        summary, body, source_type, source_reference, created_at)
                    VALUES (?, ?, 'SO_APPROVED', 'private', 'private', 'SO', 'private', CURRENT_TIMESTAMP)
                    """, UUID.randomUUID().toString(), employee);
            assertThat(iterator.next()).isEqualTo("event:changed");
            assertThat(iterator.next()).isEqualTo("data:sync");
            assertThat(iterator.next()).isEmpty();
            assertThat(iterator.hasNext()).isFalse();
        }
        assertThat(sent.count()).isEqualTo(sentBefore + 1);
        assertThat(delay.count()).isEqualTo(recordedBefore + 1);
        await().atMost(Duration.ofSeconds(2)).until(() -> streams.subscriberCount() == existing);
    }

    @Test
    @Timeout(16)
    void reconnectSignalsResyncAndDisconnectReleasesSubscription() throws Exception {
        int existing = streams.subscriberCount();
        service.accept(event(employee, "offline"));
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(5000);
            socket.setSoLinger(true, 0);
            String request = "GET " + STREAM + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nAccept: text/event-stream\r\nAuthorization: Bearer " + token + "\r\n\r\n";
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            var reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            assertThat(reader.readLine()).contains("200");
            assertThat(reader.lines().anyMatch("event:ready"::equals)).isTrue();
            assertThat(get(INBOX, token, 200).at("/data/content/0/sourceId").asString()).isEqualTo("offline");
            assertThat(streams.subscriberCount()).isEqualTo(existing + 1);
        }
        await().atMost(Duration.ofSeconds(12)).until(() -> streams.subscriberCount() == existing);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void logsOnlyValidatedRequestId(CapturedOutput output) throws Exception {
        String valid = "abcdef0123456789abcdef0123456789";
        for (String value : List.of(valid, "bad-request-id", valid.toUpperCase())) {
            var request = request(INBOX, token).header("X-Request-Id", value).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            String actual = response.headers().firstValue("X-Request-Id").orElseThrow();
            assertThat(actual).matches("[0-9a-f]{32}");
            if (value.equals(valid)) {
                assertThat(actual).isEqualTo(valid);
            }
            await().atMost(Duration.ofSeconds(2))
                    .untilAsserted(() -> assertThat(output.getAll()).contains("requestId=" + actual));
            assertThat(output.getAll()).doesNotContain(token, "bad-request-id");
        }
    }

    private NotificationEvent event(String recipient, String source) {
        return new NotificationEvent(UUID.randomUUID().toString(), EventType.SO_APPROVED,
                recipient, "SO", source, OffsetDateTime.parse(TIME));
    }

    private long version() {
        return jdbc.queryForObject("SELECT COALESCE(MAX(version), 0) FROM notification_inbox_versions "
                + "WHERE recipient_employee_number = ?", Long.class, employee);
    }

    private HttpRequest.Builder request(String path, String bearer) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        return bearer == null ? builder : builder.header("Authorization", "Bearer " + bearer);
    }

    private HttpResponse<java.util.stream.Stream<String>> stream(int seconds) throws Exception {
        return client.send(request(STREAM, TestAccessTokens.issue(employee, "HQ_STAFF", seconds))
                .header("Accept", "text/event-stream").build(), HttpResponse.BodyHandlers.ofLines());
    }

    private JsonNode get(String path, String bearer, int expected) throws Exception {
        var response = client.send(request(path, bearer).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(expected);
        return mapper.readTree(response.body());
    }

    private int post(String id, String time) throws Exception {
        String body = """
                {"eventId":"%s","type":"PO_CONFIRMED","recipientEmployeeNumber":"%s",
                 "sourceType":"PO","sourceId":"PO1","occurredAt":"%s"}
                """.formatted(id, employee, time);
        var request = request("/internal/notifications/events", TestAccessTokens.issue("erp-procurement",
                "NOTIFICATION_PUBLISHER", 60)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode();
    }
}
