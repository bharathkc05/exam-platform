package com.examplatform.shared.web;

/**
 * Stable machine-readable error codes carried in the {@code code} member of every problem+json response
 * (ARCHITECTURE §6.1). Clients branch on these; never rename one.
 */
public final class ErrorCodes {

    public static final String MALFORMED_REQUEST = "MALFORMED_REQUEST";
    public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String TOKEN_EXPIRED = "TOKEN_EXPIRED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String CSRF_INVALID = "CSRF_INVALID";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String METHOD_NOT_ALLOWED = "METHOD_NOT_ALLOWED";
    public static final String UNSUPPORTED_MEDIA_TYPE = "UNSUPPORTED_MEDIA_TYPE";
    public static final String CONCURRENT_MODIFICATION = "CONCURRENT_MODIFICATION";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String IDEMPOTENCY_KEY_REUSED = "IDEMPOTENCY_KEY_REUSED";
    public static final String REQUEST_IN_PROGRESS = "REQUEST_IN_PROGRESS";
    public static final String PAYLOAD_TOO_LARGE = "PAYLOAD_TOO_LARGE";
    public static final String SERVICE_UNAVAILABLE = "SERVICE_UNAVAILABLE";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    // identity (M2)
    public static final String INVALID_CREDENTIALS = "INVALID_CREDENTIALS";
    public static final String REFRESH_TOKEN_INVALID = "REFRESH_TOKEN_INVALID";
    public static final String ACTION_TOKEN_INVALID = "ACTION_TOKEN_INVALID";
    public static final String WEAK_PASSWORD = "WEAK_PASSWORD";
    public static final String EMAIL_TAKEN = "EMAIL_TAKEN";
    public static final String EXTERNAL_ID_TAKEN = "EXTERNAL_ID_TAKEN";
    public static final String COHORT_CODE_TAKEN = "COHORT_CODE_TAKEN";
    public static final String COHORT_MEMBER_NOT_STUDENT = "COHORT_MEMBER_NOT_STUDENT";
    public static final String IMPORT_HAS_ERRORS = "IMPORT_HAS_ERRORS";
    public static final String SELF_MODIFICATION_FORBIDDEN = "SELF_MODIFICATION_FORBIDDEN";
    public static final String INVALID_STATE_TRANSITION = "INVALID_STATE_TRANSITION";

    // assessment (M3)
    public static final String QUESTION_NOT_DRAFT = "QUESTION_NOT_DRAFT";
    public static final String PAPER_FROZEN = "PAPER_FROZEN";
    /** PRD QB-8: a bank whose questions a paper uses cannot be deleted (archive it instead). */
    public static final String BANK_IN_USE = "BANK_IN_USE";
    public static final String PAPER_NOT_PUBLISHABLE = "PAPER_NOT_PUBLISHABLE";

    // delivery (M4)
    public static final String EXAM_HAS_NO_CANDIDATES = "EXAM_HAS_NO_CANDIDATES";

    // delivery: attempt runtime (M5)
    public static final String CHECK_WINDOW_CLOSED = "CHECK_WINDOW_CLOSED";
    public static final String CHECK_REQUIRED = "CHECK_REQUIRED";
    public static final String CHECK_EXPIRED = "CHECK_EXPIRED";
    public static final String CONSENT_REQUIRED = "CONSENT_REQUIRED";
    public static final String CONSENT_VERSION_MISMATCH = "CONSENT_VERSION_MISMATCH";
    public static final String DECLARATION_VERSION_MISMATCH = "DECLARATION_VERSION_MISMATCH";
    public static final String OUTSIDE_ENTRY_WINDOW = "OUTSIDE_ENTRY_WINDOW";
    public static final String ACCESS_CODE_INVALID = "ACCESS_CODE_INVALID";
    public static final String SNAPSHOT_NOT_READY = "SNAPSHOT_NOT_READY";
    public static final String EXAM_OPEN_ELSEWHERE = "EXAM_OPEN_ELSEWHERE";
    public static final String SESSION_REVOKED = "SESSION_REVOKED";
    public static final String ATTEMPT_NOT_IN_PROGRESS = "ATTEMPT_NOT_IN_PROGRESS";
    public static final String ATTEMPT_PAUSED = "ATTEMPT_PAUSED";
    public static final String ATTEMPT_CLOSED = "ATTEMPT_CLOSED";
    public static final String SECTION_LOCKED = "SECTION_LOCKED";
    public static final String INVALID_ANSWER = "INVALID_ANSWER";

    // delivery: grading and results (M7)
    public static final String OVERRIDE_REJECTED = "OVERRIDE_REJECTED";
    public static final String RESULTS_NOT_RELEASED = "RESULTS_NOT_RELEASED";

    private ErrorCodes() {
    }

    /** Fallback code for framework-raised errors that carry only an HTTP status. */
    static String forStatus(int status) {
        return switch (status) {
            case 400 -> MALFORMED_REQUEST;
            case 401 -> UNAUTHENTICATED;
            case 403 -> FORBIDDEN;
            case 404 -> NOT_FOUND;
            case 405 -> METHOD_NOT_ALLOWED;
            case 409 -> CONCURRENT_MODIFICATION;
            case 413 -> PAYLOAD_TOO_LARGE;
            case 415 -> UNSUPPORTED_MEDIA_TYPE;
            case 429 -> RATE_LIMITED;
            case 503 -> SERVICE_UNAVAILABLE;
            default -> status >= 500 ? INTERNAL_ERROR : MALFORMED_REQUEST;
        };
    }
}
