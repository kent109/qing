package com.gemform.qing.interfaces.common;

import java.util.List;

/** 统一响应壳：code / message / data / errors。 */
public record ApiResultDTO<T>(Integer code, String message, T data, List<ErrorInfo> errors) {

    public static <T> ApiResultDTO<T> success(T data) {
        return new ApiResultDTO<>(0, "success", data, List.of());
    }

    public static <T> ApiResultDTO<T> fail(ErrorInfo error) {
        return fail(List.of(error));
    }

    public static <T> ApiResultDTO<T> fail(List<ErrorInfo> errors) {
        return new ApiResultDTO<>(1, "failed", null, errors);
    }
}
