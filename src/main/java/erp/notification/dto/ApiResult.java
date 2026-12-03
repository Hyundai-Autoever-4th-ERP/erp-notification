package erp.notification.dto;

import erp.notification.exception.ApiError;

public record ApiResult<T>(boolean success, T data, ApiError error) {
    public static <T> ApiResult<T> success(T data) {
        return new ApiResult<>(true, data, null);
    }

    public static ApiResult<Void> failure(String code, String message) {
        return new ApiResult<>(false, null, new ApiError(code, message));
    }
}
