package com.examplatform.assessment.domain.question;

import com.examplatform.assessment.api.Difficulty;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The authored, versioned content of a question (PRD QB-1). Tags are normalized (trimmed, lowercased,
 * de-duplicated) so pool filters match regardless of how they were typed. Stems are Markdown, rendered by the
 * client with raw HTML disabled.
 */
public record QuestionContent(String stem, Difficulty difficulty, List<String> tags, BigDecimal defaultMarks,
                              QuestionPayload payload) {

    public QuestionContent {
        stem = stem == null ? null : stem.strip();
        tags = normalizeTags(tags);
        defaultMarks = defaultMarks == null ? null : defaultMarks.setScale(2, RoundingMode.HALF_UP);
    }

    public static List<String> normalizeTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String tag : tags) {
            if (tag != null && !tag.isBlank()) {
                normalized.add(tag.strip().toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(normalized);
    }
}
