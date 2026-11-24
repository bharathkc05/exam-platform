package com.examplatform.identity.domain;

/**
 * A domain rule of the identity aggregates was violated (illegal status transition, invalid value). The
 * application layer translates it into a 409/400 problem.
 */
public class IdentityRuleViolation extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public IdentityRuleViolation(String message) {
        super(message);
    }
}
