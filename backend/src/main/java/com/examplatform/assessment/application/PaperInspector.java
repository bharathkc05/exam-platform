package com.examplatform.assessment.application;

import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.assessment.domain.paper.ExamPaper;
import com.examplatform.assessment.domain.paper.ItemSelection;
import com.examplatform.assessment.domain.paper.PaperChecks;
import com.examplatform.assessment.domain.paper.PaperItem;
import com.examplatform.assessment.domain.paper.QuestionRef;
import com.examplatform.assessment.persistence.AssessmentQueries;
import com.examplatform.assessment.persistence.QuestionBankRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Loads the question data a paper depends on: FIXED version refs and pool candidates, either live (a DRAFT paper:
 * what the pool would contain now) or frozen (AD-14: exactly the set materialized at freeze).
 */
@Component
class PaperInspector {

    private final AssessmentQueries queries;
    private final QuestionBankRepository banks;

    PaperInspector(AssessmentQueries queries, QuestionBankRepository banks) {
        this.queries = queries;
        this.banks = banks;
    }

    Map<UUID, QuestionRef> fixedRefs(ExamPaper paper) {
        List<UUID> ids = items(paper).stream()
                .map(PaperItem::selection)
                .filter(ItemSelection.Fixed.class::isInstance)
                .map(s -> ((ItemSelection.Fixed) s).questionId())
                .toList();
        return queries.refs(ids);
    }

    /** Live candidates per POOL item; a missing bank yields no candidates. */
    Map<UUID, List<QuestionRef>> liveCandidates(ExamPaper paper) {
        Map<UUID, List<QuestionRef>> candidates = new LinkedHashMap<>();
        for (PaperItem item : items(paper)) {
            if (item.selection() instanceof ItemSelection.Pool pool) {
                candidates.put(item.id(), banks.existsById(pool.bankId())
                        ? queries.poolCandidates(pool.bankId(), pool.tagsAll(), pool.difficulty())
                        : List.of());
            }
        }
        return candidates;
    }

    Map<UUID, List<QuestionRef>> frozenCandidates(ExamPaper paper) {
        List<UUID> poolItems = items(paper).stream()
                .filter(item -> item.selection() instanceof ItemSelection.Pool)
                .map(PaperItem::id)
                .toList();
        return queries.frozenPoolMembers(poolItems);
    }

    PaperValidation validate(ExamPaper paper) {
        return PaperChecks.validate(paper, fixedRefs(paper),
                paper.isFrozen() ? frozenCandidates(paper) : liveCandidates(paper));
    }

    private static List<PaperItem> items(ExamPaper paper) {
        List<PaperItem> items = new ArrayList<>();
        paper.sections().forEach(section -> items.addAll(section.items()));
        return items;
    }
}
