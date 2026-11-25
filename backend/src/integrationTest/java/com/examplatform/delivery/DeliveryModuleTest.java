package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import com.examplatform.assessment.api.GradingFacade;
import com.examplatform.assessment.api.PaperFacade;
import com.examplatform.assessment.api.PaperStatus;
import com.examplatform.assessment.api.PaperSummary;
import com.examplatform.assessment.api.PaperValidation;
import com.examplatform.assessment.api.QuestionContentFacade;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.api.ResolvedPaper;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.delivery.application.ExamInput;
import com.examplatform.delivery.application.ExamService;
import com.examplatform.delivery.application.SnapshotService;
import com.examplatform.delivery.application.SnapshotStore;
import com.examplatform.delivery.domain.exam.ProctoringPreset;
import com.examplatform.delivery.domain.exam.ResultReleaseMode;
import com.examplatform.delivery.domain.exam.ResultVisibility;
import com.examplatform.identity.api.AccommodationDefaults;
import com.examplatform.identity.api.CohortFacade;
import com.examplatform.identity.api.IdentityFacade;
import com.examplatform.shared.ids.UuidV7;
import com.examplatform.shared.security.CurrentUser;
import com.examplatform.shared.security.Role;
import com.examplatform.shared.web.RequestOrigin;
import com.examplatform.support.InfrastructureContainers;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Boots delivery with identity and assessment replaced by mocked facades (CLAUDE.md §7): proves delivery depends
 * only on their published APIs.
 */
@ApplicationModuleTest(mode = ApplicationModuleTest.BootstrapMode.DIRECT_DEPENDENCIES)
class DeliveryModuleTest extends InfrastructureContainers {

    @MockitoBean PaperFacade papers;
    @MockitoBean QuestionContentFacade content;
    @MockitoBean GradingFacade grading;
    @MockitoBean CohortFacade cohorts;
    @MockitoBean IdentityFacade identity;

    @Autowired ExamService exams;
    @Autowired SnapshotService snapshots;
    @Autowired SnapshotStore store;
    @Autowired JdbcClient jdbc;
    @Autowired UuidV7 ids;
    @Autowired Clock clock;

    @Test
    @DisplayName("EXM-4 / SNP-1: publish and snapshot generation work purely against the identity and assessment facades")
    void publishAndSnapshotThroughFacades() {
        UUID examiner = ids.next();
        UUID paperId = ids.next();
        UUID cohortId = ids.next();
        UUID student = ids.next();
        UUID question = ids.next();
        UUID paperItem = ids.next();
        CurrentUser actor = new CurrentUser(examiner, Role.EXAMINER, "sid", clock.instant().plusSeconds(600));
        Instant t0 = clock.instant().plus(Duration.ofHours(3)).truncatedTo(ChronoUnit.SECONDS);

        given(papers.summary(paperId)).willReturn(Optional.of(new PaperSummary(paperId, "P", examiner,
                PaperStatus.DRAFT, 1, 1, BigDecimal.ONE)));
        given(papers.validateForPublish(paperId)).willReturn(new PaperValidation(List.of()));
        given(cohorts.existing(any())).willReturn(Set.of(cohortId));
        given(cohorts.members(any())).willReturn(Set.of(student));
        given(identity.summaries(any())).willReturn(List.of());
        given(identity.accommodationDefaults(student)).willReturn(Optional.of(new AccommodationDefaults(50, false)));
        given(papers.resolveForAttempt(eq(paperId), anyLong())).willAnswer(inv -> new ResolvedPaper(paperId,
                inv.getArgument(1), List.of(new ResolvedPaper.Section(1, "S", null, null, List.of(new ResolvedPaper.Item(
                paperItem + "-0", paperItem, question, QuestionType.MCQ_SINGLE,
                new ScoringRuleDto(BigDecimal.ONE, BigDecimal.ZERO, null), List.of("a", "b")))))));
        given(content.studentViews(any())).willReturn(List.of());

        var exam = exams.create(actor, new ExamInput("Module exam", null, paperId, List.of(cohortId), List.of(),
                t0, t0.plus(Duration.ofMinutes(30)), t0.plus(Duration.ofHours(2)), 60, null, ProctoringPreset.NONE,
                null, false, null, ResultReleaseMode.MANUAL, ResultVisibility.SCORE_ONLY, false, null, null, null),
                RequestOrigin.system());
        exams.publish(actor, exam.id(), RequestOrigin.system());

        verify(papers).freeze(paperId);
        assertThat(jdbc.sql("SELECT extra_time_seconds FROM delivery.exam_candidates WHERE exam_id = :e AND user_id = :u")
                .param("e", exam.id()).param("u", student).query(Integer.class).single()).isEqualTo(1800);
        assertThat(snapshots.generateFor(exam.id(), clock.instant())).isEqualTo(1);
        UUID attempt = jdbc.sql("SELECT id FROM delivery.exam_attempts WHERE exam_id = :e")
                .param("e", exam.id()).query(UUID.class).single();
        assertThat(store.snapshot(attempt)).hasValueSatisfying(s ->
                assertThat(s.sections().getFirst().items().getFirst().opaqueToStable().values())
                        .containsExactlyInAnyOrder("a", "b"));
    }
}
