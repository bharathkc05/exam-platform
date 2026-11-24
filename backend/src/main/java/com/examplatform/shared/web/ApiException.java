package com.examplatform.shared.web;

import java.util.Objects;
import org.springframework.http.HttpStatus;

/**
 * An expected, client-facing failure rendered as problem+json with a stable {@link ErrorCodes code}.
 * {@code currentState} is set on 409 responses so the client can refresh to the real state (PRD §7.1).
 */
public class ApiException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final HttpStatus status;
    private final String code;
    private final String currentState;

    public ApiException(HttpStatus status, String code, String detail) {
        this(status, code, detail, null);
    }

    public ApiException(HttpStatus status, String code, String detail, String currentState) {
        super(detail);
        this.status = Objects.requireNonNull(status, "status");
        this.code = Objects.requireNonNull(code, "code");
        this.currentState = currentState;
    }

    public static ApiException notFound(String detail) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCodes.NOT_FOUND, detail);
    }

    public static ApiException forbidden(String detail) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCodes.FORBIDDEN, detail);
    }

    public static ApiException conflict(String code, String detail, String currentState) {
        return new ApiException(HttpStatus.CONFLICT, code, detail, currentState);
    }

    public static ApiException badRequest(String code, String detail) {
        return new ApiException(HttpStatus.BAD_REQUEST, code, detail);
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String currentState() {
        return currentState;
    }
}
