package com.examplatform.assessment.domain.paper;

import com.examplatform.assessment.api.MultiPolicy;
import java.math.BigDecimal;
import java.util.List;

/** The editable structure of a paper, applied as a whole while the paper is a DRAFT. */
public record PaperSpec(String title, List<SectionSpec> sections) {

    public PaperSpec {
        sections = sections == null ? List.of() : List.copyOf(sections);
    }

    /** @param durationSeconds optional section time limit (PRD PAP-1, ATT-3) */
    public record SectionSpec(String title, String instructions, Integer durationSeconds, boolean shuffleItems,
                              List<ItemSpec> items) {
        public SectionSpec {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    /** PRD PAP-3/PAP-4. */
    public record ItemSpec(ItemSelection selection, BigDecimal marks, BigDecimal negativeMarks, MultiPolicy multiPolicy,
                           boolean shuffleOptions) {
    }
}
