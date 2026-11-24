package com.examplatform.identity.api;

/** PRD USR-4 / ACC-1: profile-level defaults; per-exam accommodations live in delivery. */
public record AccommodationDefaults(int extraTimePct, boolean accessibilityMode) {

    public AccommodationDefaults {
        if (extraTimePct < 0 || extraTimePct > 100) {
            throw new IllegalArgumentException("extraTimePct must be within 0..100");
        }
    }
}
