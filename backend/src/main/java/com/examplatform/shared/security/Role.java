package com.examplatform.shared.security;

/** Platform roles (PRD §2). Spring authorities are {@code ROLE_<name>}. */
public enum Role {
    ADMIN,
    EXAMINER,
    PROCTOR,
    STUDENT;

    public String authority() {
        return "ROLE_" + name();
    }
}
