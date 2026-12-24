package erp.notification.service;

import erp.notification.exception.NotificationError;
import erp.notification.repository.NotificationRepository;
import erp.notification.repository.NotificationRepository.InboxVersion;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class NotificationStreams {
    private static final Duration HEARTBEAT = Duration.ofSeconds(5);
    private static final InboxVersion EMPTY = new InboxVersion(0L, null);
    private static final int CONNECTIONS_PER_BATCH = 4;
    private static final int CHANGE_SLOTS = 20;
    private static final long CHANGE_INTERVAL_MILLIS = 10L;

    private final Duration maxConnection;
    private final Counter opened;
    private final Counter changedSuccess;
    private final Counter changedFailure;
    private final Counter pollFailures;
    private final AtomicLong lastPoll = new AtomicLong();
    private final Timer changeDelay;
    private final NotificationRepository repository;
    private final Set<Subscription> subscriptions = ConcurrentHashMap.newKeySet();

    public NotificationStreams(NotificationRepository repository, MeterRegistry metrics,
                               @Value("${notification.stream.seconds:25}") int seconds) {
        if (seconds < 25 || seconds > 120) {
            throw new IllegalArgumentException("notification.stream.seconds must be between 25 and 120");
        }
        this.maxConnection = Duration.ofSeconds(seconds);
        this.repository = repository;
        metrics.gauge("erp.sse.active", subscriptions, Set::size);
        this.opened = metrics.counter("erp.sse.opened");
        this.changedSuccess = metrics.counter("erp.sse.changed", "result", "success");
        this.changedFailure = metrics.counter("erp.sse.changed", "result", "failure");
        this.pollFailures = metrics.counter("erp.sse.poll.failures");
        metrics.gauge("erp.sse.poll.last.success.timestamp.seconds", lastPoll);
        this.changeDelay = Timer.builder("erp.sse.change.delay")
                .description("Time from the most recent inbox version change to successful changed signal write")
                .publishPercentileHistogram()
                .maximumExpectedValue(Duration.ofMinutes(2))
                .register(metrics);
    }

    public SseEmitter open(String employee, Instant expiresAt) {
        // 버전을 먼저 읽어야 초기 목록 동기화 중 들어온 변경도 다음 조회에서 감지한다.
        long version = repository.inboxVersions(List.of(employee)).getOrDefault(employee, EMPTY).version();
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
            opened.increment();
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
        Map<String, InboxVersion> versions;
        try {
            versions = repository.inboxVersions(recipients);
            lastPoll.set(Instant.now().getEpochSecond());
        } catch (RuntimeException failure) {
            pollFailures.increment();
            throw failure;
        }
        int changed = 0;
        for (var subscription : active) {
            InboxVersion latest = versions.getOrDefault(subscription.employee, EMPTY);
            long delay = latest.version() == subscription.version ? 0 : changeDelayMillis(changed++);
            subscription.publish(latest, delay);
        }
    }

    // 목록 재조회가 한꺼번에 몰리지 않도록 전송 시점을 나누고, 마지막 시간대 뒤에는 처음부터 재사용한다.
    static long changeDelayMillis(int index) {
        int batch = index / CONNECTIONS_PER_BATCH;
        return (batch % CHANGE_SLOTS) * CHANGE_INTERVAL_MILLIS;
    }

    void sendChanged(SseEmitter emitter, Instant changedAt) throws IOException {
        try {
            emitter.send(SseEmitter.event().name("changed").data("sync"));
        } catch (IOException | IllegalStateException failure) {
            changedFailure.increment();
            throw failure;
        }
        Instant sentAt = Instant.now();
        changedSuccess.increment();
        // 변경 시각이 없거나 DB 시계가 서버보다 앞서 있으면 지연 시간으로 집계하지 않는다.
        if (changedAt != null && !sentAt.isBefore(changedAt)) {
            changeDelay.record(Duration.between(changedAt, sentAt));
        }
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

        private void publish(InboxVersion latest, long delay) {
            if (!Instant.now().isBefore(deadline)) {
                close();
                return;
            }
            if (latest.version() == version && Instant.now().isBefore(lastWrite.plus(HEARTBEAT))) {
                return;
            }
            // 느린 연결의 쓰기 대기가 다른 직원의 알림과 다음 조회를 막지 않도록 한다.
            if (sending.compareAndSet(false, true)) {
                Thread.startVirtualThread(() -> send(latest, delay));
            }
        }

        private void send(InboxVersion latest, long delay) {
            try {
                if (delay > 0) {
                    Thread.sleep(delay);
                }
                if (!subscriptions.contains(this) || !Instant.now().isBefore(deadline)) {
                    close();
                    return;
                }
                if (latest.version() == version) {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                } else {
                    sendChanged(emitter, latest.changedAt());
                    version = latest.version();
                }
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
