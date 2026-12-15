package erp.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

public record NotificationPage(List<NotificationResponse> content, int page, int size,
                               long totalElements, long totalPages,
                               @Schema(types = {"string", "null"}, description = "다음 조회의 cursor에 넣을 알림 ID입니다. 마지막이면 null입니다.")
                               String nextCursor) {}
