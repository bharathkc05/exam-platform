package com.examplatform.assessment.application;

import com.examplatform.assessment.api.GradingFacade;
import com.examplatform.assessment.api.OverrideRejectedException;
import com.examplatform.assessment.api.ScoringRuleDto;
import com.examplatform.assessment.domain.grading.GradeResult;
import com.examplatform.assessment.domain.grading.GradingEngine;
import com.examplatform.assessment.domain.paper.ExamPaper;
import com.examplatform.assessment.domain.paper.ItemSelection;
import com.examplatform.assessment.domain.paper.PaperItem;
import com.examplatform.assessment.domain.paper.QuestionRef;
import com.examplatform.assessment.domain.question.FibPayload;
import com.examplatform.assessment.domain.question.McqPayload;
import com.examplatform.assessment.domain.question.Question;
import com.examplatform.assessment.domain.question.QuestionContent;
import com.examplatform.assessment.domain.question.QuestionPayload;
import com.examplatform.assessment.domain.question.TrueFalsePayload;
import com.examplatform.assessment.domain.validation.ValidationResult;
import com.examplatform.assessment.domain.validation.ValidatorRegistry;
import com.examplatform.assessment.persistence.AssessmentQueries;
import com.examplatform.assessment.persistence.GradingOverrideDao;
import com.examplatform.assessment.persistence.PaperRepository;
import com.examplatform.assessment.persistence.QuestionRepository;
import com.examplatform.shared.ids.UuidV7;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Grading behind {@link GradingFacade} (PRD GRD-1..6, AD-5): grades against the pinned question version, or the
 * exam's active override for that paper item and version. Only scores and key-free explanations leave this class.
 */
@Service
class GradingService implements GradingFacade {

    private static final Logger log = LoggerFactory.getLogger(GradingService.class);

    private record Target(UUID paperItemId, UUID questionId) {
    }

    private record ActiveOverride(UUID id, QuestionPayload payload, ScoringRuleDto rule) {
    }

    private final QuestionRepository questions;
    private final PaperRepository papers;
    private final AssessmentQueries queries;
    private final GradingOverrideDao overrides;
    private final ValidatorRegistry validators;
    private final UuidV7 ids;
    private final JsonMapper json;
    private final Clock clock;
    private final GradingEngine engine = new GradingEngine(note -> log.warn("FIB regex timed out ({})", note));

    GradingService(QuestionRepository questions, PaperRepository papers, AssessmentQueries queries,
                   GradingOverrideDao overrides, ValidatorRegistry validators, UuidV7 ids, JsonMapper json, Clock clock) {
        this.questions = questions;
        this.papers = papers;
        this.queries = queries;
        this.overrides = overrides;
        this.validators = validators;
        this.ids = ids;
        this.json = json;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ItemScore> grade(UUID examId, List<GradeRequest> requests) {
        Map<UUID, Question> byId = questions.findAllById(requests.stream().map(GradeRequest::questionVersionId)
                        .collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Question::id, Function.identity()));
        Map<Target, ActiveOverride> active = overrides.active(examId).stream().collect(Collectors.toMap(
                o -> new Target(o.paperItemId(), o.questionId()),
                o -> new ActiveOverride(o.id(),
                        o.payloadJson() == null ? null : json.readValue(o.payloadJson(), QuestionPayload.class),
                        o.ruleJson() == null ? null : json.readValue(o.ruleJson(), ScoringRuleDto.class))));
        List<ItemScore> scores = new ArrayList<>(requests.size());
        for (GradeRequest request : requests) {
            Question question = byId.get(request.questionVersionId());
            if (question == null) {
                throw new IllegalArgumentException("Unknown question version " + request.questionVersionId());
            }
            Optional<ActiveOverride> override = Optional.ofNullable(
                    active.get(new Target(request.paperItemId(), request.questionVersionId())));
            QuestionPayload payload = override.map(ActiveOverride::payload).orElse(question.payload());
            ScoringRuleDto rule = override.map(ActiveOverride::rule).orElse(request.rule());
            GradeResult result = engine.grade(payload == null ? question.payload() : payload, request.answer(),
                    rule == null ? request.rule() : rule);
            scores.add(new ItemScore(request.itemKey(), result.awarded(), result.max(), result.explanation(),
                    override.map(ActiveOverride::id).orElse(null)));
        }
        return scores;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AnswerKey> releasedKeys(UUID examId, List<KeyRequest> requests) {
        Map<UUID, Question> byId = questions.findAllById(requests.stream().map(KeyRequest::questionVersionId)
                        .collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Question::id, Function.identity()));
        Map<Target, QuestionPayload> corrected = overrides.active(examId).stream()
                .filter(o -> o.payloadJson() != null)
                .collect(Collectors.toMap(o -> new Target(o.paperItemId(), o.questionId()),
                        o -> json.readValue(o.payloadJson(), QuestionPayload.class)));
        List<AnswerKey> keys = new ArrayList<>(requests.size());
        for (KeyRequest request : requests) {
            Question question = byId.get(request.questionVersionId());
            if (question == null) {
                throw new IllegalArgumentException("Unknown question version " + request.questionVersionId());
            }
            QuestionPayload payload = corrected.getOrDefault(new Target(request.paperItemId(), request.questionVersionId()),
                    question.payload());
            keys.add(switch (payload) {
                case McqPayload mcq -> new AnswerKey(request.itemKey(), List.copyOf(mcq.correctIds()), null, null);
                case TrueFalsePayload tf -> new AnswerKey(request.itemKey(), null, tf.correct(), null);
                case FibPayload fib -> new AnswerKey(request.itemKey(), null, null,
                        fib.blanks().stream().map(FibPayload.FibBlank::accepted).toList());
            });
        }
        return keys;
    }

    @Override
    @Transactional
    public UUID createOverride(OverrideRequest request) {
        List<String> problems = new ArrayList<>();
        ExamPaper paper = papers.findById(request.paperId())
                .orElseThrow(() -> new OverrideRejectedException(List.of("Unknown paper")));
        PaperItem item = paper.sections().stream().flatMap(s -> s.items().stream())
                .filter(i -> i.id().equals(request.paperItemId())).findFirst()
                .orElseThrow(() -> new OverrideRejectedException(List.of("The paper item is not part of this exam's paper")));
        if (!servedBy(item, request.questionVersionId())) {
            throw new OverrideRejectedException(List.of("The question version is not served by this paper item"));
        }
        Question question = questions.findById(request.questionVersionId()).orElseThrow();
        String payloadJson = null;
        if (request.payloadOverride() != null && !request.payloadOverride().isNull()) {
            QuestionPayload corrected = AssessmentMapping.toPayload(
                    json.treeToValue(request.payloadOverride(), PayloadDto.class));
            problems.addAll(compatibility(question.payload(), corrected));
            QuestionContent current = question.content();
            ValidationResult result = validators.validate(new QuestionContent(current.stem(), current.difficulty(),
                    current.tags(), current.defaultMarks(), corrected));
            if (!result.valid()) {
                result.violations().forEach(v -> problems.add(v.path() + ": " + v.message()));
            }
            payloadJson = json.writeValueAsString(corrected);
        }
        if (payloadJson == null && request.ruleOverride() == null) {
            problems.add("Give a corrected answer key, a corrected scoring rule, or both");
        }
        if (request.reason() == null || request.reason().isBlank()) {
            problems.add("A reason is required");
        }
        if (!problems.isEmpty()) {
            throw new OverrideRejectedException(problems);
        }
        UUID id = ids.next();
        overrides.replace(id, request.examId(), item.id(), question.id(), payloadJson,
                request.ruleOverride() == null ? null : json.writeValueAsString(request.ruleOverride()),
                request.reason().strip(), request.actorId(), clock.instant());
        return id;
    }

    private boolean servedBy(PaperItem item, UUID versionId) {
        return switch (item.selection()) {
            case ItemSelection.Fixed fixed -> fixed.questionId().equals(versionId);
            case ItemSelection.Pool pool -> queries.frozenPoolMembers(List.of(item.id()))
                    .getOrDefault(item.id(), List.of()).stream().map(QuestionRef::versionId).anyMatch(versionId::equals);
        };
    }

    /** A corrected key may change correctness only: same type, and for MCQ the same mode and option IDs. */
    private static List<String> compatibility(QuestionPayload original, QuestionPayload corrected) {
        List<String> problems = new ArrayList<>();
        if (original.type() != corrected.type()) {
            problems.add("The corrected key must keep the question type " + original.type());
        } else if (original instanceof McqPayload before && corrected instanceof McqPayload after) {
            Set<String> beforeIds = new HashSet<>(before.optionIds());
            if (!beforeIds.equals(new HashSet<>(after.optionIds()))) {
                problems.add("The corrected key must keep the same option IDs");
            }
        }
        return problems;
    }
}
