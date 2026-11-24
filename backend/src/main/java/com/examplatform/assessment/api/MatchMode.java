package com.examplatform.assessment.api;

/** PRD QB-2: how a fill-in-the-blank answer is compared with an accepted answer. */
public enum MatchMode {
    EXACT,
    CASE_INSENSITIVE,
    /** Java regex, always matched against the whole answer, with a 50 ms evaluation cap. */
    REGEX
}
