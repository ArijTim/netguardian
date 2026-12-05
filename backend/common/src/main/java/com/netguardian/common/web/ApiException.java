package com.netguardian.common.web;

import java.util.List;
import org.springframework.http.HttpStatus;

/** Business exception mapped to an RFC 7807 problem response by {@link GlobalExceptionHandler}. */
public class ApiException extends RuntimeException {

    public record FieldError(String field, String message) {
    }

    private final HttpStatus status;
    private final String title;
    private final List<FieldError> errors;

    public ApiException(HttpStatus status, String title, String detail, List<FieldError> errors) {
        super(detail);
        this.status = status;
        this.title = title;
        this.errors = errors == null ? List.of() : errors;
    }

    public ApiException(HttpStatus status, String title, String detail) {
        this(status, title, detail, List.of());
    }

    public static ApiException notFound(String what) {
        return new ApiException(HttpStatus.NOT_FOUND, "Not found", what + " does not exist.");
    }

    public static ApiException conflict(String detail) {
        return new ApiException(HttpStatus.CONFLICT, "Conflict", detail);
    }

    public static ApiException conflict(String detail, String field, String message) {
        return new ApiException(HttpStatus.CONFLICT, "Conflict", detail, List.of(new FieldError(field, message)));
    }

    /** 422 — the request is well-formed but violates a business rule. */
    public static ApiException rule(String title, String detail) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, title, detail);
    }

    public static ApiException rule(String title, String detail, String field, String message) {
        return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, title, detail, List.of(new FieldError(field, message)));
    }

    public static ApiException badRequest(String detail, String field, String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "Validation failed", detail, List.of(new FieldError(field, message)));
    }

    public static ApiException forbidden(String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, "Forbidden", detail);
    }

    public HttpStatus getStatus() { return status; }
    public String getTitle() { return title; }
    public List<FieldError> getErrors() { return errors; }
}
