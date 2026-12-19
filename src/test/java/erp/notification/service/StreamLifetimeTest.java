package erp.notification.service;

import erp.notification.repository.NotificationRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class StreamLifetimeTest {
    private final NotificationRepository repository = mock(NotificationRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void tokenExpiryCapsTheStream() {
        var streams = new NotificationStreams(repository, registry, 120);
        assertThat(streams.open("A", Instant.now().plusSeconds(600)).getTimeout()).isEqualTo(120000L);
        assertThat(streams.open("B", Instant.now().plusSeconds(5)).getTimeout()).isBetween(1L, 5000L);
        assertThatThrownBy(() -> streams.open("C", Instant.now().minusSeconds(1)))
                .isInstanceOf(RuntimeException.class);
        assertThat(registry.get("erp.sse.opened").counter().count()).isEqualTo(2);
    }

    @Test
    void spreadsGroupChangesWithoutDelayingTheFirstBatch() {
        assertThat(NotificationStreams.changeDelayMillis(0)).isZero();
        assertThat(NotificationStreams.changeDelayMillis(3)).isZero();
        assertThat(NotificationStreams.changeDelayMillis(4)).isEqualTo(10);
        assertThat(NotificationStreams.changeDelayMillis(39)).isEqualTo(90);
        assertThat(NotificationStreams.changeDelayMillis(79)).isEqualTo(190);
        for (int i = 80; i < 250; i++) {
            assertThat(NotificationStreams.changeDelayMillis(i)).isBetween(0L, 190L);
        }
    }

    @Test
    void rejectsUnboundedLifetime() {
        assertThatThrownBy(() -> new NotificationStreams(repository, registry, 121))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
