package com.ssafy.planner.exception;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RestControllerAdvice
public class ApiExceptionHandler {
    private static final Logger LOGGER = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private static final int MYSQL_MISSING_PARENT_ROW = 1452;

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemResponse> handleApiException(ApiException exception, HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        if (exception.retryAfterSeconds() > 0) {
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(exception.retryAfterSeconds()));
        }
        return ResponseEntity.status(exception.status())
                .headers(headers)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ProblemResponse.of(
                        exception.status().value(),
                        exception.title(),
                        exception.getMessage(),
                        request.getRequestURI(),
                        exception.code(),
                        exception.extensions()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemResponse> handleBeanValidation(
            MethodArgumentNotValidException exception,
            HttpServletRequest request) {
        List<ProblemResponse.FieldErrorDetail> errors = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> new ProblemResponse.FieldErrorDetail(
                        error.getField(),
                        constraintCode(error.getCode()),
                        error.getDefaultMessage()))
                .toList();
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "요청 값을 확인해 주세요.",
                request,
                ProblemExtensions.fieldErrors(errors));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ProblemResponse> handleConstraintViolation(
            ConstraintViolationException exception,
            HttpServletRequest request) {
        List<ProblemResponse.FieldErrorDetail> errors = exception.getConstraintViolations().stream()
                .map(violation -> new ProblemResponse.FieldErrorDetail(
                        lastPathNode(violation.getPropertyPath().toString()),
                        constraintCode(violation.getConstraintDescriptor().getAnnotation()
                                .annotationType().getSimpleName()),
                        violation.getMessage()))
                .toList();
        return problem(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "요청 값을 확인해 주세요.",
                request,
                ProblemExtensions.fieldErrors(errors));
    }

    @ExceptionHandler({
        HttpMessageNotReadableException.class,
        MethodArgumentTypeMismatchException.class,
        MissingServletRequestParameterException.class,
        MissingServletRequestPartException.class,
        MultipartException.class
    })
    ResponseEntity<ProblemResponse> handleInvalidRequest(Exception exception, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "요청 값을 확인해 주세요.", request);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<ProblemResponse> handleUploadTooLarge(Exception exception, HttpServletRequest request) {
        return handleApiException(ApiException.fileTooLarge(), request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemResponse> handleUnsupportedMediaType(Exception exception, HttpServletRequest request) {
        return handleApiException(ApiException.unsupportedMediaType(), request);
    }

    /**
     * 인증을 통과한 요청이 저장하기 전에 탈퇴가 먼저 커밋되면 users 외래키 검사에서 실패한다.
     * 다음 요청부터 받을 401과 같게 응답한다. 다른 무결성 오류는 예상하지 못한 오류 그대로 500이다.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    ResponseEntity<ProblemResponse> handleIntegrityViolation(
            DataIntegrityViolationException exception,
            HttpServletRequest request) {
        if (exception.getMostSpecificCause() instanceof SQLException cause
                && cause.getErrorCode() == MYSQL_MISSING_PARENT_ROW
                && String.valueOf(cause.getMessage()).contains("REFERENCES `users`")) {
            return handleApiException(ApiException.unauthorized(), request);
        }
        return handleUnexpected(exception, request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemResponse> handleUnexpected(Exception exception, HttpServletRequest request) {
        LOGGER.error("Unhandled request failure: {}", exception.getClass().getName());
        return problem(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "INTERNAL_ERROR",
                "요청을 처리하는 중 오류가 발생했습니다.",
                request);
    }

    private ResponseEntity<ProblemResponse> problem(
            HttpStatus status,
            String code,
            String detail,
            HttpServletRequest request) {
        return problem(status, code, detail, request, ProblemExtensions.NONE);
    }

    private ResponseEntity<ProblemResponse> problem(
            HttpStatus status,
            String code,
            String detail,
            HttpServletRequest request,
            ProblemExtensions extensions) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(ProblemResponse.of(
                        status.value(),
                        Objects.requireNonNull(status.getReasonPhrase()),
                        detail,
                        request.getRequestURI(),
                        code,
                        extensions));
    }

    /** Bean Validation 제약 이름(NotBlank)을 오류 코드 형식(NOT_BLANK)으로 바꾼다. */
    static String constraintCode(String constraint) {
        if (constraint == null || constraint.isBlank()) {
            return "INVALID";
        }
        return constraint.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toUpperCase(java.util.Locale.ROOT);
    }

    private static String lastPathNode(String path) {
        int index = path.lastIndexOf('.');
        return index < 0 ? path : path.substring(index + 1);
    }
}
