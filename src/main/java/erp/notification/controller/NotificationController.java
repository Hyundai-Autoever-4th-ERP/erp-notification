package erp.notification.controller;

import erp.notification.controller.docs.NotificationApi;
import erp.notification.domain.EventType;
import erp.notification.dto.ApiResult;
import erp.notification.dto.EventReceipt;
import erp.notification.dto.NotificationEvent;
import erp.notification.dto.NotificationPage;
import erp.notification.dto.NotificationResponse;
import erp.notification.service.NotificationService;
import java.security.Principal;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class NotificationController implements NotificationApi {
    private final NotificationService notificationService;

    public NotificationController(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @Override
    public ApiResult<NotificationPage> mine(Principal principal, Boolean read, int page, int size) {
        return ApiResult.success(notificationService.list(principal.getName(), null, read, page, size));
    }

    @Override
    public ApiResult<NotificationPage> monitor(String recipientEmployeeNumber, EventType type, Boolean read,
                                    int page, int size) {
        return ApiResult.success(notificationService.list(recipientEmployeeNumber, type, read, page, size));
    }

    @Override
    public ApiResult<NotificationResponse> markRead(long id, Principal principal) {
        return ApiResult.success(notificationService.markRead(id, principal.getName()));
    }

    @Override
    public ApiResult<EventReceipt> accept(NotificationEvent event) {
        return ApiResult.success(notificationService.accept(event));
    }
}
