package com.examplatform.assessment.application;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.api.MultiPolicy;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** The whole editable structure of a paper (PRD PAP-1..4), applied atomically while the paper is a DRAFT. */
public record PaperInput(String title, List<Section> sections) {

    public PaperInput {
        sections = sections == null ? List.of() : List.copyOf(sections);
    }

    public record Section(String title, String instructions, Integer durationSeconds, boolean shuffleItems,
                          List<Item> items) {
        public Section {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    /**
     * @param negativeMarks  defaults to 0
     * @param shuffleOptions defaults to true (PRD PAP-4); ignored for TRUE_FALSE
     */
    public record Item(Selection selection, BigDecimal marks, BigDecimal negativeMarks, MultiPolicy multiPolicy,
                       Boolean shuffleOptions) {
    }

    /** PRD PAP-2: a FIXED question version or a POOL rule. */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = Selection.Fixed.class, name = "FIXED"),
            @JsonSubTypes.Type(value = Selection.Pool.class, name = "POOL")
    })
    public sealed interface Selection permits Selection.Fixed, Selection.Pool {

        record Fixed(UUID questionId) implements Selection {
        }

        record Pool(UUID bankId, List<String> tagsAll, Difficulty difficulty, int count) implements Selection {
            public Pool {
                tagsAll = tagsAll == null ? List.of() : List.copyOf(tagsAll);
            }
        }
    }
}
