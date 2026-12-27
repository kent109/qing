package com.gemform.qing.interfaces.common;

import com.gemform.qing.domain.lyric.CommonParameterException;
import com.gemform.qing.domain.lyric.LyricsParameterException;
import com.gemform.qing.domain.lyric.LyricsSourceException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** 全局异常处理：统一响应壳 + 错误码，系统类错误固定文案防信息泄露。 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BindException.class)
    public ResponseEntity<ApiResultDTO<Void>> handleBindException(BindException exception) {
        List<ErrorInfo> errors =
                exception.getBindingResult().getFieldErrors().stream()
                        .map(GlobalExceptionHandler::toErrorInfo)
                        .toList();
        if (errors.isEmpty()) {
            errors = List.of(ErrorCode.COMMON_1001.toErrorInfo());
        }
        return ResponseEntity.badRequest().body(ApiResultDTO.fail(errors));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiResultDTO<Void>> handleNoResourceFound(
            NoResourceFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResultDTO.fail(ErrorCode.COMMON_1004.toErrorInfo()));
    }

    @ExceptionHandler(CommonParameterException.class)
    public ResponseEntity<ApiResultDTO<Void>> handleCommonParameterException(
            CommonParameterException exception) {
        return ResponseEntity.badRequest()
                .body(ApiResultDTO.fail(ErrorCode.COMMON_1001.toErrorInfo()));
    }

    @ExceptionHandler(LyricsParameterException.class)
    public ResponseEntity<ApiResultDTO<Void>> handleParameterException(
            LyricsParameterException exception) {
        return ResponseEntity.badRequest()
                .body(ApiResultDTO.fail(ErrorCode.LYRIC_1101.toErrorInfo()));
    }

    @ExceptionHandler(LyricsSourceException.class)
    public ResponseEntity<ApiResultDTO<Void>> handleSourceException(
            LyricsSourceException exception) {
        log.error("lyrics source unavailable", exception);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(ApiResultDTO.fail(ErrorCode.LYRIC_1102.toErrorInfo()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResultDTO<Void>> handleUnexpected(Exception exception) {
        log.error("unexpected error", exception);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ApiResultDTO.fail(ErrorCode.SYSTEM_1000.toErrorInfo()));
    }

    private static ErrorInfo toErrorInfo(FieldError fieldError) {
        String field = fieldError.getField();
        return new ErrorInfo(
                ErrorCode.COMMON_1001.errCode(),
                "参数 " + field + " 不合法",
                "Invalid parameter: " + field);
    }
}
