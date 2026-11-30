package com.examplatform.assessment.application;

import com.examplatform.assessment.api.StudentQuestionView;
import com.examplatform.assessment.domain.paper.ExamPaper;
import com.examplatform.assessment.domain.paper.ExamSection;
import com.examplatform.assessment.domain.paper.ItemSelection;
import com.examplatform.assessment.domain.paper.PaperItem;
import com.examplatform.assessment.domain.paper.PaperSpec;
import com.examplatform.assessment.domain.question.FibPayload;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.Question;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.examplatform.assessment.domain.question.QuestionPayload;
import com.examplatform.assessment.domain.question.TrueFalsePayload;
import com.examplatform.shared.web.ValidationFailedException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Maps between the web-facing DTOs and the assessment domain, which controllers never see (ARCH §2.4 rule 3). */
final class AssessmentMapping {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] ID_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private AssessmentMapping() {
    }

    // ---- questions ---------------------------------------------------------------------------------------

    /** Builds domain content; MCQ options without an ID get a new stable one. */
    static QuestionContent toContent(QuestionInput input) {
        if (input.payload() == null) {
            throw new ValidationFailedException("Question is invalid",
                    List.of(new ValidationFailedException.FieldError("payload", "Payload is required")));
        }
        return new QuestionContent(input.stem(), input.difficulty(), input.tags(), input.defaultMarks(),
                toPayload(input.payload()));
    }

    static QuestionPayload toPayload(PayloadDto dto) {
        return switch (dto) {
            case PayloadDto.Mcq mcq -> {
                if (mcq.mode() == null) {
                    throw new ValidationFailedException("Question is invalid",
                            List.of(new ValidationFailedException.FieldError("payload.mode", "Mode is required")));
                }
                Set<String> used = new HashSet<>();
                mcq.options().stream().map(PayloadDto.Option::id).filter(id -> id != null && !id.isBlank()).forEach(used::add);
                List<McqPayload.McqOption> options = new ArrayList<>();
                for (PayloadDto.Option option : mcq.options()) {
                    String id = option.id() == null || option.id().isBlank() ? newOptionId(used) : option.id();
                    options.add(new McqPayload.McqOption(id, option.text() == null ? null : option.text().strip(),
                            option.correct()));
                }
                yield new McqPayload(mcq.mode(), options);
            }
            case PayloadDto.TrueFalse tf -> new TrueFalsePayload(tf.correct());
            case PayloadDto.FillBlank fib -> new FibPayload(fib.blanks().stream()
                    .map(b -> {
                        if (b.mode() == null) {
                            throw new ValidationFailedException("Question is invalid", List.of(
                                    new ValidationFailedException.FieldError("payload.blanks.mode", "Match mode is required")));
                        }
                        return new FibPayload.FibBlank(b.accepted(), b.mode(),
                                b.trimWhitespace() == null || b.trimWhitespace(),
                                b.collapseWhitespace() == null || b.collapseWhitespace());
                    })
                    .toList());
        };
    }

    static PayloadDto toDto(QuestionPayload payload) {
        return switch (payload) {
            case McqPayload mcq -> new PayloadDto.Mcq(mcq.mode(), mcq.options().stream()
                    .map(o -> new PayloadDto.Option(o.id(), o.text(), o.correct())).toList());
            case TrueFalsePayload tf -> new PayloadDto.TrueFalse(tf.correct());
            case FibPayload fib -> new PayloadDto.FillBlank(fib.blanks().stream()
                    .map(b -> new PayloadDto.Blank(b.accepted(), b.mode(), b.trimWhitespace(), b.collapseWhitespace()))
                    .toList());
        };
    }

    static QuestionView toView(Question q) {
        QuestionContent content = q.content();
        return new QuestionView(q.id(), q.lineageId(), q.versionNo(), q.bankId(), q.type(), q.status(), q.isCurrent(),
                content.stem(), content.difficulty(), content.tags(), content.defaultMarks(), toDto(q.payload()),
                q.createdBy(), q.createdAt(), q.publishedAt());
    }

    /** PRD QB-6: the separate student read model; nothing that could carry correctness. */
    static StudentQuestionView toStudentView(Question q) {
        return switch (q.payload()) {
            case McqPayload mcq -> new StudentQuestionView(q.id(), q.type(), q.content().stem(),
                    mcq.options().stream().map(o -> new StudentQuestionView.Option(o.id(), o.text())).toList(), 0);
            case TrueFalsePayload tf -> new StudentQuestionView(q.id(), q.type(), q.content().stem(), List.of(), 0);
            case FibPayload fib -> new StudentQuestionView(q.id(), q.type(), q.content().stem(), List.of(),
                    fib.blanks().size());
        };
    }

    private static String newOptionId(Set<String> used) {
        while (true) {
            StringBuilder id = new StringBuilder("o");
            for (int i = 0; i < 8; i++) {
                id.append(ID_ALPHABET[RANDOM.nextInt(ID_ALPHABET.length)]);
            }
            if (used.add(id.toString())) {
                return id.toString();
            }
        }
    }

    // ---- papers ------------------------------------------------------------------------------------------

    static PaperSpec toSpec(PaperInput input) {
        List<ValidationFailedException.FieldError> errors = new ArrayList<>();
        List<PaperSpec.SectionSpec> sections = new ArrayList<>();
        for (int s = 0; s < input.sections().size(); s++) {
            PaperInput.Section section = input.sections().get(s);
            List<PaperSpec.ItemSpec> items = new ArrayList<>();
            for (int i = 0; i < section.items().size(); i++) {
                PaperInput.Item item = section.items().get(i);
                String path = "sections[" + s + "].items[" + i + "]";
                if (item.selection() == null) {
                    errors.add(new ValidationFailedException.FieldError(path + ".selection", "Selection is required"));
                    continue;
                }
                if (item.marks() == null) {
                    errors.add(new ValidationFailedException.FieldError(path + ".marks", "Marks are required"));
                    continue;
                }
                ItemSelection selection = switch (item.selection()) {
                    case PaperInput.Selection.Fixed fixed -> fixed.questionId() == null ? null
                            : new ItemSelection.Fixed(fixed.questionId());
                    case PaperInput.Selection.Pool pool -> pool.bankId() == null || pool.count() < 1
                            || pool.count() > ItemSelection.Pool.MAX_COUNT ? null
                            : new ItemSelection.Pool(pool.bankId(), pool.tagsAll(), pool.difficulty(), pool.count());
                };
                if (selection == null) {
                    errors.add(new ValidationFailedException.FieldError(path + ".selection",
                            "FIXED needs questionId; POOL needs bankId and a count of 1.." + ItemSelection.Pool.MAX_COUNT));
                    continue;
                }
                items.add(new PaperSpec.ItemSpec(selection, item.marks(), item.negativeMarks(), item.multiPolicy(),
                        item.shuffleOptions() == null || item.shuffleOptions()));
            }
            sections.add(new PaperSpec.SectionSpec(section.title(), section.instructions(), section.durationSeconds(),
                    section.shuffleItems(), items));
        }
        if (!errors.isEmpty()) {
            throw new ValidationFailedException("Paper is invalid", errors);
        }
        return new PaperSpec(input.title(), sections);
    }

    static PaperView toView(ExamPaper paper) {
        List<PaperView.Section> sections = new ArrayList<>();
        for (ExamSection section : paper.sections()) {
            List<PaperView.Item> items = new ArrayList<>();
            for (PaperItem item : section.items()) {
                PaperInput.Selection selection = switch (item.selection()) {
                    case ItemSelection.Fixed fixed -> new PaperInput.Selection.Fixed(fixed.questionId());
                    case ItemSelection.Pool pool -> new PaperInput.Selection.Pool(pool.bankId(), pool.tagsAll(),
                            pool.difficulty(), pool.count());
                };
                items.add(new PaperView.Item(item.id(), item.ordinal(), selection, item.marks(), item.negativeMarks(),
                        item.multiPolicy(), item.shuffleOptions()));
            }
            sections.add(new PaperView.Section(section.id(), section.ordinal(), section.title(), section.instructions(),
                    section.durationSeconds(), section.shuffleItems(), items));
        }
        return new PaperView(paper.id(), paper.title(), paper.ownerId(), paper.status(), paper.itemCount(),
                paper.totalMarks(), paper.createdAt(), sections, paper.archivedAt());
    }
}
