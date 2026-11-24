package com.examplatform.shared.web;

import java.net.URI;
import java.util.Locale;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;

/** Builds RFC 9457 problem details with the platform's {@code code} and optional {@code currentState}. */
public final class Problems {

    public static final String CODE = "code";
    public static final String CURRENT_STATE = "currentState";

    private Problems() {
    }

    public static ProblemDetail of(HttpStatusCode status, String code, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(typeOf(code));
        problem.setProperty(CODE, code);
        return problem;
    }

    public static ProblemDetail of(HttpStatusCode status, String code, String detail, String currentState) {
        ProblemDetail problem = of(status, code, detail);
        if (currentState != null) {
            problem.setProperty(CURRENT_STATE, currentState);
        }
        return problem;
    }

    /** Adds a {@code code} derived from the status to a framework-built problem that lacks one. */
    static void ensureCode(ProblemDetail problem) {
        if (problem.getProperties() == null || !problem.getProperties().containsKey(CODE)) {
            String code = ErrorCodes.forStatus(problem.getStatus());
            problem.setType(typeOf(code));
            problem.setProperty(CODE, code);
        }
    }

    private static URI typeOf(String code) {
        return URI.create("urn:examplatform:problem:" + code.toLowerCase(Locale.ROOT).replace('_', '-'));
    }
}
