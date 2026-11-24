package com.examplatform.assessment.persistence;

import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.domain.question.Question;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface QuestionRepository extends JpaRepository<Question, UUID> {

    Optional<Question> findByLineageIdAndStatus(UUID lineageId, QuestionStatus status);

    List<Question> findAllByLineageIdOrderByVersionNoAsc(UUID lineageId);

    Optional<Question> findFirstByLineageIdOrderByVersionNoDesc(UUID lineageId);

    /** The current version of every lineage in a bank with the given status, for export (PRD QB-5). */
    List<Question> findAllByBankIdAndStatusAndCurrentTrueOrderByCreatedAtAsc(UUID bankId, QuestionStatus status);

    /**
     * Clears the current flag of the lineage's previously published version so a new version can become current
     * (single-current index; the immutability trigger allows this one change). Keeps the persistence context.
     */
    @Modifying(flushAutomatically = true)
    @Query("update Question q set q.current = false where q.lineageId = :lineageId and q.current = true")
    int clearCurrent(UUID lineageId);
}
