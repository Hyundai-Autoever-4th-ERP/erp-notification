package erp.notification.controller;

import erp.notification.controller.docs.NotificationApi;
import erp.notification.domain.EventType;
import erp.notification.dto.ApiResult;
import erp.notification.dto.EventReceipt;
import erp.notification.dto.NotificationEvent;
import erp.notification.dto.NotificationPage;
import erp.notification.dto.NotificationResponse;
import erp.notification.exception.NotificationError;
import erp.notification.service.NotificationService;
import erp.notification.service.NotificationStreams;
import java.security.Principal;
import java.time.Instant;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
public class NotificationController implements NotificationApi {
    private final NotificationService notificationService;
    private final NotificationStreams streams;

    public NotificationController(NotificationService notificationService, NotificationStreams streams) {
        this.notificationService = notificationService;
        this.streams = streams;
    }

    @Override
    public ApiResult<NotificationPage> mine(Principal principal, Boolean read, int page, int size, Long cursor) {
        return ApiResult.success(notificationService.list(principal.getName(), null, read, page, size, cursor));
    }

    @Override
    public SseEmitter stream(Authentication authentication) {
        if (!(authentication.getDetails() instanceof Instant expiresAt)) {
            throw NotificationError.unauthorized();
        }
        return streams.open(authentication.getName(), expiresAt);
    }

    @Override
    public ApiResult<NotificationPage> monitor(String recipientEmployeeNumber, EventType type, Boolean read,
                                    int page, int size, Long cursor) {
        return ApiResult.success(notificationService.list(recipientEmployeeNumber, type, read, page, size, cursor));
    }

    @Override
    public ApiResult<NotificationResponse> markRead(long id, Principal principal) {
        return ApiResult.success(notificationService.markRead(id, principal.getName()));
    }

    @Override
    public ApiResult<EventReceipt> accept(NotificationEvent event, Principal principal) {
        String source = switch (event.type()) {
            case SO_REQUESTED, SO_APPROVED, SO_REJECTED, SO_SHIPPED, SO_ARRIVED -> "SO";
            case PO_CONFIRMED, PO_RECEIVED -> "PO";
            case STOCK_LOW -> "STOCK";
        };
        String publisher = switch (source) {
            case "SO" -> "erp-sales";
            case "PO" -> "erp-procurement";
            default -> "erp-inventory";
        };
        if (!publisher.equals(principal.getName()) || !source.equals(event.sourceType())) {
            throw NotificationError.forbidden();
        }
        return ApiResult.success(notificationService.accept(event));
    }
}
