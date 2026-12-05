package com.payflow.api;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

@RestControllerAdvice
class ApiExceptionHandler {
    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail notFound(NoSuchElementException error, HttpServletRequest request) { return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", error.getMessage(), request, List.of()); }

    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class, MissingRequestHeaderException.class,
            HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ProblemDetail badRequest(Exception error, HttpServletRequest request) {
        List<Map<String, String>> fields = error instanceof MethodArgumentNotValidException validation
                ? validation.getBindingResult().getFieldErrors().stream().map(e -> Map.of("field", e.getField(), "message", String.valueOf(e.getDefaultMessage()))).toList()
                : List.of();
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", error.getMessage(), request, fields);
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException error, HttpServletRequest request) { return problem(HttpStatus.CONFLICT, "STATE_CONFLICT", error.getMessage(), request, List.of()); }

    // Database exception text can name tables and constraints, so callers get a fixed message instead.
    @ExceptionHandler({OptimisticLockingFailureException.class, DataIntegrityViolationException.class})
    ProblemDetail dataConflict(Exception error, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, "STATE_CONFLICT", "The request conflicts with a concurrent change. Retry with the same Idempotency-Key.", request, List.of());
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception error, HttpServletRequest request) {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "The request could not be completed", request, List.of());
    }

    private ProblemDetail problem(HttpStatus status, String code, String message, HttpServletRequest request, List<Map<String, String>> fields) {
        ProblemDetail detail = ProblemDetail.forStatusAndDetail(status, message == null ? status.getReasonPhrase() : message);
        detail.setTitle(status.getReasonPhrase());
        detail.setProperty("errorCode", code);
        detail.setProperty("correlationId", request.getAttribute(CorrelationIdFilter.ATTRIBUTE));
        detail.setProperty("fieldErrors", fields);
        return detail;
    }
}
