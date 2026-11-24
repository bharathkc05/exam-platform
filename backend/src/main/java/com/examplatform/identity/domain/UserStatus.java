package com.examplatform.identity.domain;

/** Lifecycle of an account (PRD USR-2, USR-5). Users are never hard-deleted. */
public enum UserStatus {
    /** Created by an admin; no password yet, waiting for the invite to be accepted. */
    INVITED,
    ACTIVE,
    /** Soft-deactivated; cannot log in, all sessions revoked (PRD AUTH-7). */
    DEACTIVATED,
    /** DPDP erasure applied (P2); terminal. */
    ANONYMIZED
}
