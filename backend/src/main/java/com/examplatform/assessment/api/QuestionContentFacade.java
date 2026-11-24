package com.examplatform.assessment.api;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Student-safe question content (PRD QB-6). A separate read model, not a filtered copy: the returned type has no
 * field that could carry correctness, accepted answers or hidden tests.
 */
public interface QuestionContentFacade {

    /** Views of the given versions, in no particular order; unknown IDs are omitted. */
    List<StudentQuestionView> studentViews(Collection<UUID> questionVersionIds);
}
