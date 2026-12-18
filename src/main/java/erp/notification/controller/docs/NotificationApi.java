package erp.notification.controller.docs;

import erp.notification.domain.EventType;
import erp.notification.dto.ApiResult;
import erp.notification.dto.EventReceipt;
import erp.notification.dto.NotificationEvent;
import erp.notification.dto.NotificationPage;
import erp.notification.dto.NotificationResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "알림")
@SecurityRequirement(name = "bearerAuth")
public interface NotificationApi {
    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "요청 값 오류",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "401", description = "인증 실패",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @GetMapping("/api/v1/notifications")
    @Operation(summary = "내 알림 목록", description = "최신순으로 조회합니다. read를 생략하면 읽음 여부와 관계없이 반환합니다.")
    ApiResult<NotificationPage> mine(Principal principal, @RequestParam(required = false) Boolean read,
                                 @Parameter(schema = @Schema(type = "integer", format = "int32",
                                         minimum = "0", defaultValue = "0"))
                                 @RequestParam(defaultValue = "0") int page,
                                 @Parameter(schema = @Schema(type = "integer", format = "int32",
                                         minimum = "1", maximum = "100", defaultValue = "20"))
                                 @RequestParam(defaultValue = "20") int size,
                                 @Parameter(description = "직전 응답의 nextCursor를 같은 필터로 전달합니다. page는 생략하거나 0으로 둡니다.",
                                         schema = @Schema(type = "integer", format = "int64", minimum = "1"))
                                 @RequestParam(required = false) Long cursor);

    @GetMapping(value = "/api/v1/notifications/stream", produces = "text/event-stream")
    @Operation(summary = "내 알림 변경 신호", description = "연결 직후 ready, 본인 알림함이 변경되면 changed 신호가 옵니다. "
            + "신호를 받으면 내 알림 목록을 다시 조회합니다. Swagger UI에서는 연결이 끝난 뒤(기본 25초(설정 상한 120초)) "
            + "신호가 한꺼번에 보일 수 있습니다. 토큰이 만료되면 연결이 종료되며, 재연결에는 유효한 액세스 토큰이 필요합니다.")
    @ApiResponse(responseCode = "200", description = "알림 내용 없는 SSE 신호",
            content = @Content(mediaType = "text/event-stream", schema = @Schema(type = "string"),
                    examples = @ExampleObject(name = "sync", summary = "연결 후 알림함이 변경된 경우",
                            value = "event:ready\ndata:sync\n\nevent:changed\ndata:sync\n\n")))
    @ApiResponse(responseCode = "401", description = "인증 실패",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "403", description = "권한 없음",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResult.class)))
    SseEmitter stream(@Parameter(hidden = true) Authentication authentication);

    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "요청 값 오류",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "401", description = "인증 실패",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "403", description = "권한 없음",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @GetMapping("/api/v1/notifications/admin")
    @Operation(summary = "전체 알림 모니터링", description = "ADMIN 전용. 사번, 이벤트 종류, 읽음 여부로 검색합니다.")
    ApiResult<NotificationPage> monitor(@RequestParam(required = false) String recipientEmployeeNumber,
                                    @RequestParam(required = false) EventType type,
                                    @RequestParam(required = false) Boolean read,
                                    @Parameter(schema = @Schema(type = "integer", format = "int32",
                                            minimum = "0", defaultValue = "0"))
                                    @RequestParam(defaultValue = "0") int page,
                                    @Parameter(schema = @Schema(type = "integer", format = "int32",
                                            minimum = "1", maximum = "100", defaultValue = "20"))
                                    @RequestParam(defaultValue = "20") int size,
                                    @Parameter(description = "직전 응답의 nextCursor를 같은 필터로 전달합니다. page는 생략하거나 0으로 둡니다.",
                                            schema = @Schema(type = "integer", format = "int64", minimum = "1"))
                                    @RequestParam(required = false) Long cursor);

    @ApiResponse(responseCode = "200", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "인증 실패",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "404", description = "본인 알림을 찾을 수 없음",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @PatchMapping("/api/v1/notifications/{id}/read")
    @Operation(summary = "내 알림 읽음 처리", description = "반복 호출해도 처음 읽은 시각을 유지합니다.")
    ApiResult<NotificationResponse> markRead(@PathVariable long id, Principal principal);

    @ApiResponse(responseCode = "400", description = "요청 값 오류",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "401", description = "인증 실패",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "403", description = "권한 없음",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @ApiResponse(responseCode = "409", description = "같은 이벤트 키의 내용 불일치",
            content = @Content(schema = @Schema(implementation = ApiResult.class)))
    @PostMapping("/internal/notifications/events")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "도메인 이벤트 접수", description = "발신 서비스 전용. 재시도 시 같은 eventId와 내용을 사용합니다.")
    @ApiResponse(responseCode = "202", description = "이벤트 접수", useReturnTypeSchema = true)
    ApiResult<EventReceipt> accept(@Valid @RequestBody NotificationEvent event, Principal principal);
}
