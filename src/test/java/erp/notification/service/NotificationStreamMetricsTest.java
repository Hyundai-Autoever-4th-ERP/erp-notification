package erp.notification.service;

import erp.notification.repository.NotificationRepository;
import erp.notification.repository.NotificationRepository.InboxVersion;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class NotificationStreamMetricsTest {
    private final NotificationRepository repository = mock(NotificationRepository.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final NotificationStreams streams = new NotificationStreams(repository, metrics, 25);

    @Test
    void pollFailurePreservesTheLastSuccessAndRecoveryUsesTheLatestChange() {
        var last = metrics.get("erp.sse.poll.last.success.timestamp.seconds").gauge();
        var failures = metrics.get("erp.sse.poll.failures").counter();
        var delay = metrics.get("erp.sse.change.delay").timer();
        streams.poll();
        assertThat(last.value()).isZero();
        streams.open("A", Instant.now().plusSeconds(25));
        when(repository.inboxVersions(Set.of("A"))).thenReturn(Map.of())
                .thenThrow(new IllegalStateException("lookup failed"))
                .thenReturn(Map.of("A", new InboxVersion(3, Instant.now().minusSeconds(2))));
        streams.poll();
        double success = last.value();
        assertThat(success).isPositive();
        assertThatThrownBy(streams::poll).isInstanceOf(IllegalStateException.class);
        assertThat(failures.count()).isOne();
        assertThat(last.value()).isEqualTo(success);
        assertThat(sent("success")).isZero();
        streams.poll();
        await().atMost(Duration.ofSeconds(2)).until(() -> delay.count() == 1);
        assertThat(sent("success")).isOne();
        assertThat(delay.totalTime(TimeUnit.SECONDS)).isGreaterThanOrEqualTo(2);
    }

    @Test
    void missingOrFutureChangeTimeDoesNotProduceAZeroDelaySample() throws IOException {
        var emitter = new SseEmitter();
        streams.sendChanged(emitter, null);
        streams.sendChanged(emitter, Instant.now().plusSeconds(60));
        assertThat(sent("success")).isEqualTo(2);
        assertThat(metrics.get("erp.sse.change.delay").timer().count()).isZero();
    }

    @Test
    void failedWriteIsNotASuccessfulDelaySample() throws IOException {
        var emitter = mock(SseEmitter.class);
        doThrow(new IOException("disconnected")).when(emitter).send(any(SseEmitter.SseEventBuilder.class));
        assertThatThrownBy(() -> streams.sendChanged(emitter, Instant.now())).isInstanceOf(IOException.class);
        assertThat(sent("failure")).isOne();
        assertThat(sent("success")).isZero();
        assertThat(metrics.get("erp.sse.change.delay").timer().count()).isZero();
    }

    private double sent(String result) {
        return metrics.get("erp.sse.changed").tag("result", result).counter().count();
    }
}
