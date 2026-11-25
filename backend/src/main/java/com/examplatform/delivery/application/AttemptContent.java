package com.examplatform.delivery.application;

import com.examplatform.assessment.api.StudentQuestionView;
import com.examplatform.delivery.domain.attempt.DeadlinePolicy;
import com.examplatform.delivery.domain.attempt.ExamAttempt;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Renders an attempt's snapshot for the candidate (PRD ATT-3, ATT-7, SNP-4, QB-6): sections with their status and
 * items with options in this candidate's order under opaque IDs. Stable option IDs never leave this class.
 */
@Component
class AttemptContent {

    private final SnapshotStore store;

    AttemptContent(SnapshotStore store) {
        this.store = store;
    }

    /** Sections with durations scaled by the candidate's accommodation factor (PRD ACC-2). */
    List<AttemptViews.SectionSummary> summaries(SnapshotContent snapshot, ExamAttempt attempt, Duration duration) {
        List<AttemptViews.SectionSummary> sections = new ArrayList<>();
        for (SnapshotContent.Section section : snapshot.sections()) {
            AttemptViews.SectionStatus status = section.ordinal() < attempt.currentSection()
                    ? AttemptViews.SectionStatus.LOCKED
                    : section.ordinal() == attempt.currentSection()
                            ? AttemptViews.SectionStatus.CURRENT : AttemptViews.SectionStatus.UPCOMING;
            Integer scaled = section.durationSeconds() == null ? null
                    : Math.toIntExact(DeadlinePolicy.scaledSection(Duration.ofSeconds(section.durationSeconds()),
                            duration, attempt.extra()).toSeconds());
            sections.add(new AttemptViews.SectionSummary(section.ordinal(), section.title(), scaled,
                    section.items().size(), status));
        }
        return sections;
    }

    AttemptViews.Section section(SnapshotContent.Section section, ExamAttempt attempt) {
        List<UUID> versionIds = section.items().stream().map(SnapshotContent.Item::questionVersionId).toList();
        Map<UUID, StudentQuestionView> views = store.questionViews(versionIds);
        List<AttemptViews.Item> items = section.items().stream().map(item -> item(item, views.get(item.questionVersionId())))
                .toList();
        boolean current = section.ordinal() == attempt.currentSection();
        return new AttemptViews.Section(section.ordinal(), section.title(), section.instructions(), !current,
                current ? attempt.sectionDeadlineAt() : null, items);
    }

    private static AttemptViews.Item item(SnapshotContent.Item item, StudentQuestionView view) {
        if (view == null) {
            throw new IllegalStateException("No content for question version " + item.questionVersionId());
        }
        Map<String, String> textByStable = view.options().stream()
                .collect(Collectors.toMap(StudentQuestionView.Option::id, StudentQuestionView.Option::text));
        List<AttemptViews.Option> options = item.optionOrder().stream()
                .map(opaque -> new AttemptViews.Option(opaque, textByStable.get(item.opaqueToStable().get(opaque))))
                .toList();
        return new AttemptViews.Item(item.itemKey(), item.type(), view.stem(), options, view.blankCount(),
                item.rule().marks(), item.rule().negativeMarks());
    }

    static Function<SnapshotContent, SnapshotContent.Section> sectionAt(int ordinal) {
        return snapshot -> snapshot.sections().stream().filter(s -> s.ordinal() == ordinal).findFirst()
                .orElseThrow(() -> new IllegalStateException("No section " + ordinal));
    }
}
