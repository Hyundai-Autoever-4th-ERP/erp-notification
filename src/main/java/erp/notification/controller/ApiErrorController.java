package erp.notification.controller;

import erp.notification.dto.ApiResult;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Hidden
@RestController
class ApiErrorController implements ErrorController {
    @RequestMapping("${spring.web.error.path:${error.path:/error}}")
    ResponseEntity<ApiResult<Void>> error(HttpServletRequest request) {
        Object value = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE);
        int status = value instanceof Integer code ? code : 500;
        HttpStatus httpStatus = HttpStatus.resolve(status);
        String code = httpStatus == null ? "HTTP_" + status : httpStatus.name();
        String message = httpStatus == null ? "요청을 처리할 수 없습니다." : httpStatus.getReasonPhrase();
        return ResponseEntity.status(status).body(ApiResult.failure(code, message));
    }
}
