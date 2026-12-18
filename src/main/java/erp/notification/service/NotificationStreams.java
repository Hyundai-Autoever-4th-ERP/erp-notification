package erp.notification.service;

import erp.notification.exception.NotificationError;
import erp.notification.repository.NotificationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class NotificationStreams {
    private final Duration maxConnection;
    private final MeterRegistry metrics;
    private static final Duration HEARTBEAT = Duration.ofSeconds(5);
    private final NotificationRepository repository;
    private final Set<Subscription> subscriptions = ConcurrentHashMap.newKeySet();

    public NotificationStreams(NotificationRepository repository, MeterRegistry metrics,
                               @Value("${notification.stream.seconds:25}") int seconds) {
        if (seconds < 25 || seconds > 120) {
            throw new IllegalArgumentException("notification.stream.seconds must be between 25 and 120");
        }
        this.maxConnection = Duration.ofSeconds(seconds);
        this.metrics = metrics;
        metrics.gauge("erp.sse.active", subscriptions, Set::size);
        this.repository = repository;
    }

    public SseEmitter open(String employee, Instant expiresAt) {
        // 버전을 먼저 읽어야 초기 목록 동기화 중 들어온 변경도 다음 조회에서 감지한다.
        long version = repository.inboxVersions(List.of(employee)).getOrDefault(employee, 0L);
        Instant now = Instant.now();
        long lifetime = Math.min(maxConnection.toMillis(), Duration.between(now, expiresAt).toMillis());
        if (lifetime < 1) {
            throw NotificationError.unauthorized();
        }
        var emitter = new SseEmitter(lifetime) {
            @Override
            protected void extendResponse(ServerHttpResponse response) {
                super.extendResponse(response);
                response.getHeaders().set("X-Accel-Buffering", "no");
                response.getHeaders().setCacheControl("no-store");
            }
        };
        var subscription = new Subscription(employee, emitter, now.plusMillis(lifetime), version);
        emitter.onCompletion(() -> subscriptions.remove(subscription));
        emitter.onError(error -> subscriptions.remove(subscription));
        emitter.onTimeout(subscription::close);
        try {
            emitter.send(SseEmitter.event().name("ready").data("sync"));
            subscriptions.add(subscription);
            metrics.counter("erp.sse.opened").increment();
        } catch (IOException failure) {
            emitter.completeWithError(failure);
        }
        return emitter;
    }

    int subscriberCount() {
        return subscriptions.size();
    }

    @Scheduled(fixedDelay = 1000)
    void poll() {
        var active = List.copyOf(subscriptions);
        if (active.isEmpty()) {
            return;
        }
        var recipients = active.stream().map(s -> s.employee).collect(Collectors.toSet());
        var versions = repository.inboxVersions(recipients);
        int changed = 0;
        for (var subscription : active) {
            long latest = versions.getOrDefault(subscription.employee, 0L);
            long delay = latest == subscription.version ? 0 : changeDelayMillis(changed++);
            subscription.publish(latest, delay);
        }
    }

    // 변경 직후 목록 재조회를 분산한다. 80개 초과 시 같은 시간대를 재사용해 예약 지연을 제한한다.
    static long changeDelayMillis(int index) {
        return (index / 4 % 20) * 10L;
    }

    private final class Subscription {
        private final String employee;
        private final SseEmitter emitter;
        private final Instant deadline;
        private final AtomicBoolean sending = new AtomicBoolean();
        private volatile long version;
        private volatile Instant lastWrite = Instant.now();

        private Subscription(String employee, SseEmitter emitter, Instant deadline, long version) {
            this.employee = employee;
            this.emitter = emitter;
            this.deadline = deadline;
            this.version = version;
        }

        private void publish(long latest, long delay) {
            if (!Instant.now().isBefore(deadline)) {
                close();
                return;
            }
            if (latest == version && Instant.now().isBefore(lastWrite.plus(HEARTBEAT))) {
                return;
            }
            // 느린 연결의 쓰기 대기가 다른 직원의 알림과 다음 조회를 막지 않도록 한다.
            if (sending.compareAndSet(false, true)) {
                Thread.startVirtualThread(() -> send(latest, delay));
            }
        }

        private void send(long latest, long delay) {
            try {
                if (delay > 0) {
                    Thread.sleep(delay);
                }
                if (!subscriptions.contains(this) || !Instant.now().isBefore(deadline)) {
                    close();
                    return;
                }
                emitter.send(latest == version ? SseEmitter.event().comment("keepalive")
                        : SseEmitter.event().name("changed").data("sync"));
                version = latest;
                lastWrite = Instant.now();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException disconnected) {
                subscriptions.remove(this);
            } finally {
                sending.set(false);
            }
        }

        private void close() {
            if (subscriptions.remove(this)) {
                emitter.complete();
            }
        }
    }
}
