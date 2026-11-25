package com.examplatform.delivery.domain.answer;

import com.examplatform.assessment.api.QuestionType;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Answer payload validation against the delivered item (PRD SAV-7, SAV-4, F20). Pure: no framework.
 */
public final class AnswerRules {

    /** PRD SAV-7: each blank value is at most this many characters. */
    public static final int MAX_BLANK_LENGTH = 500;

    private AnswerRules() {
    }

    /**
     * @param blankCount the item's number of blanks (FILL_BLANK only)
     * @return whether the payload counts as answered
     * @throws InvalidAnswerException if the payload does not fit the delivered item
     */
    public static boolean validate(SnapshotContent.Item item, int blankCount, AnswerPayload payload) {
        if (payload == null) {
            throw new InvalidAnswerException("payload is required");
        }
        QuestionType type = item.type();
        return switch (payload) {
            case AnswerPayload.Choice choice when type == QuestionType.MCQ_SINGLE -> {
                requireDelivered(choice.optionIds(), item.optionOrder());
                if (choice.optionIds().size() > 1) {
                    throw new InvalidAnswerException("A single-choice item takes at most one option");
                }
                yield choice.optionIds().size() == 1;
            }
            case AnswerPayload.Choice choice when type == QuestionType.MCQ_MULTI -> {
                requireDelivered(choice.optionIds(), item.optionOrder());
                yield !choice.optionIds().isEmpty();
            }
            case AnswerPayload.TrueFalse trueFalse when type == QuestionType.TRUE_FALSE -> trueFalse.value() != null;
            case AnswerPayload.FillBlank fib when type == QuestionType.FILL_BLANK -> {
                if (fib.blanks().size() != blankCount) {
                    throw new InvalidAnswerException("Expected " + blankCount + " blanks");
                }
                if (fib.blanks().stream().anyMatch(b -> b.length() > MAX_BLANK_LENGTH)) {
                    throw new InvalidAnswerException("Each blank is at most " + MAX_BLANK_LENGTH + " characters");
                }
                yield fib.blanks().stream().anyMatch(b -> !b.isBlank());
            }
            default -> throw new InvalidAnswerException("Answer kind does not match the item type " + type);
        };
    }

    private static void requireDelivered(List<String> selected, List<String> delivered) {
        Set<String> seen = new HashSet<>();
        for (String id : selected) {
            if (!delivered.contains(id)) {
                throw new InvalidAnswerException("Unknown option for this item");
            }
            if (!seen.add(id)) {
                throw new InvalidAnswerException("Duplicate option");
            }
        }
    }
}
