package erp.notification.dto;

import erp.notification.domain.EventType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;

public record NotificationEvent(
        @NotBlank @Size(max = 100) String eventId,
        @NotNull EventType type,
        @NotBlank @Size(max = 40) String recipientEmployeeNumber,
        @NotBlank @Size(max = 40) String sourceType,
        @NotBlank @Size(max = 100) String sourceId,
        @Schema(description = "오프셋 필수. 마이크로초 단위까지 허용하며 재시도 시 최초 발생 시각을 유지합니다.",
                example = "2026-12-15T09:00:00.123456+09:00")
        @NotNull OffsetDateTime occurredAt
) {}
