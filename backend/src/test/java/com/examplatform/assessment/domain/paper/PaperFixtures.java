package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Builders for paper-domain tests. */
final class PaperFixtures {

    static final Instant NOW = Instant.parse("2026-11-24T10:00:00Z");

    private PaperFixtures() {
    }

    static QuestionRef mcq(int options) {
        UUID id = UUID.randomUUID();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < options; i++) {
            ids.add("o" + i);
        }
        return new QuestionRef(id, id, QuestionType.MCQ_SINGLE, QuestionStatus.PUBLISHED, ids);
    }

    static QuestionRef trueFalse() {
        UUID id = UUID.randomUUID();
        return new QuestionRef(id, id, QuestionType.TRUE_FALSE, QuestionStatus.PUBLISHED, List.of());
    }

    static List<QuestionRef> mcqs(int count) {
        List<QuestionRef> refs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            refs.add(mcq(4));
        }
        return refs;
    }

    static PaperSpec.ItemSpec fixed(QuestionRef ref) {
        return new PaperSpec.ItemSpec(new ItemSelection.Fixed(ref.versionId()), new BigDecimal("2"), BigDecimal.ZERO,
                null, true);
    }

    static PaperSpec.ItemSpec pool(UUID bankId, int count) {
        return new PaperSpec.ItemSpec(new ItemSelection.Pool(bankId, List.of(), null, count), new BigDecimal("1"),
                new BigDecimal("0.25"), null, true);
    }

    static PaperSpec.SectionSpec section(String title, boolean shuffleItems, PaperSpec.ItemSpec... items) {
        return new PaperSpec.SectionSpec(title, null, null, shuffleItems, List.of(items));
    }

    static ExamPaper paper(PaperSpec.SectionSpec... sections) {
        return ExamPaper.create(UUID.randomUUID(), UUID.randomUUID(), new PaperSpec("Paper", List.of(sections)),
                UUID::randomUUID, NOW);
    }

    /** The paper's items in authored order. */
    static List<PaperItem> items(ExamPaper paper) {
        List<PaperItem> items = new ArrayList<>();
        paper.sections().forEach(s -> items.addAll(s.items()));
        return items;
    }
}
