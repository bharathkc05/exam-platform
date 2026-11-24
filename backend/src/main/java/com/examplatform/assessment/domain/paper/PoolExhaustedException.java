package com.examplatform.assessment.domain.paper;

import java.util.UUID;

/**
 * PRD F2: a frozen paper's pools cannot fill an attempt. Impossible after a successful freeze (pools are
 * materialized, versions immutable), so this signals corrupted data and must fail loudly.
 */
public class PoolExhaustedException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public PoolExhaustedException(UUID paperId) {
        super("frozen pools of paper " + paperId + " cannot fill an attempt without repeating a question");
    }
}
