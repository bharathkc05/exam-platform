package com.examplatform.proctoring.domain;

/** PRD FLG-3 risk bands; HIGH sorts first in the review queue (REV-2). */
public enum Band {
    LOW,
    MEDIUM,
    HIGH;

    public boolean atLeast(Band other) {
        return compareTo(other) >= 0;
    }
}
