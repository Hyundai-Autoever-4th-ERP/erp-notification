package erp.notification.service;

import erp.notification.domain.EventType;
import erp.notification.dto.EventReceipt;
import erp.notification.dto.NotificationEvent;
import erp.notification.dto.NotificationPage;
import erp.notification.dto.NotificationResponse;
import erp.notification.exception.NotificationError;
import erp.notification.repository.NotificationRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class NotificationService {
    private final NotificationRepository notificationRepository;

    private final Timer delivery;

    public NotificationService(NotificationRepository notificationRepository, MeterRegistry metrics) {
        this.delivery = Timer.builder("erp.notification.delivery")
                .description("Time from event occurrence to first inbox commit per recipient")
                .publishPercentileHistogram()
                .maximumExpectedValue(Duration.ofMinutes(5))
                .register(metrics);
        this.notificationRepository = notificationRepository;
    }

    @Transactional
    public EventReceipt accept(NotificationEvent event) {
        LocalDateTime time = event.occurredAt().withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        if (time.getNano() % 1000 != 0) {
            throw NotificationError.invalid();
        }
        var id = notificationRepository.insert(event, time);
        if (id.isPresent()) {
            notificationRepository.deliverInApp(id.get());
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    delivery.record(Duration.between(event.occurredAt().toInstant(), Instant.now()));
                }
            });
        } else if (!notificationRepository.matches(event, time)) {
            throw NotificationError.conflict();
        }
        return new EventReceipt(event.eventId(), true);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public NotificationPage list(String employeeNumber, EventType type, Boolean read, int page, int size, Long cursor) {
        if (page < 0 || size < 1 || size > 100 || (cursor != null && (cursor <= 0 || page != 0))) {
            throw NotificationError.invalid();
        }
        return notificationRepository.find(employeeNumber, type, read, page, size, cursor);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public NotificationResponse markRead(long id, String employeeNumber) {
        return notificationRepository.markRead(id, employeeNumber).orElseThrow(NotificationError::missing);
    }
}
