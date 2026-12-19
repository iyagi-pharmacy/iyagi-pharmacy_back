package com.iyagi.iyagipharmacy_back.global.exception;

import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

/** 애플리케이션과 Spring MVC에서 발생한 오류를 공통 API 응답으로 변환한다. */
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 서비스에서 지정한 업무 오류의 상태와 코드를 그대로 전달한다. */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResponse<Void>> handleBusinessException(BusinessException exception) {
        ErrorCode errorCode = exception.getErrorCode();
        return ResponseEntity.status(errorCode.getStatus())
                .body(ApiResponse.failure(errorCode.getCode(), errorCode.getMessage()));
    }

    /** 검증에 실패한 필드 이름과 사유를 묶어 입력 오류로 반환한다. */
    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<ApiResponse<Void>> handleValidationException(BindException exception) {
        var errors = exception.getBindingResult().getFieldErrors();
        Map<String, String> fieldErrors = new LinkedHashMap<>();

        for (var error : errors) {
            // 한 필드가 여러 검증에 실패하면 화면에 표시할 첫 번째 사유를 사용한다.
            fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage());
        }

        // 기존 클라이언트가 읽는 message 형식도 유지한다.
        String message = errors.stream()
                .map(error -> error.getField() + ": lear" + error.getDefaultMessage())
                .collect(Collectors.joining(", "));

        ErrorCode code = ErrorCode.INVALID_INPUT;
        return ResponseEntity.status(code.getStatus())
                .body(ApiResponse.failure(code.getCode(), message, fieldErrors));
    }

    /** JSON을 해석할 수 없거나 필수 멀티파트 데이터가 빠진 경우 400으로 응답한다. */
    @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestPartException.class})
    public ResponseEntity<ApiResponse<Void>> handleUnreadableInput() {
        ErrorCode errorCode = ErrorCode.INVALID_INPUT;
        return ResponseEntity.status(errorCode.getStatus())
                .body(ApiResponse.failure(errorCode.getCode(), errorCode.getMessage()));
    }

    /** HTTP 업로드 처리에서 용량 제한을 넘긴 경우 공통 형식의 413으로 응답한다. */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleUploadTooLarge() {
        ErrorCode errorCode = ErrorCode.UPLOAD_TOO_LARGE;
        return ResponseEntity.status(errorCode.getStatus())
                .body(ApiResponse.failure(errorCode.getCode(), errorCode.getMessage()));
    }
}
