package com.examplatform.delivery.application;

import com.examplatform.assessment.api.QuestionContentFacade;
import com.examplatform.assessment.api.StudentQuestionView;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.delivery.persistence.AttemptSnapshotDao;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Snapshot and question-view caches (ARCHITECTURE §5.3: {@code snap:{attemptId}}, {@code qv:{questionVersionId}}).
 * PostgreSQL is the source of truth; reads fall back to it when Redis misses or is down (PRD F8).
 */
@Component
public class SnapshotStore {

    static final Duration QUESTION_VIEW_TTL = Duration.ofHours(24);
    static final Duration REFILL_TTL = Duration.ofHours(6);
    private static final Logger log = LoggerFactory.getLogger(SnapshotStore.class);

    private final StringRedisTemplate redis;
    private final AttemptSnapshotDao dao;
    private final JsonMapper json;
    private final QuestionContentFacade content;

    SnapshotStore(StringRedisTemplate redis, AttemptSnapshotDao dao, JsonMapper json, QuestionContentFacade content) {
        this.redis = redis;
        this.dao = dao;
        this.json = json;
        this.content = content;
    }

    /** The attempt's snapshot: Redis first, then PostgreSQL (re-warming the cache). */
    public Optional<SnapshotContent> snapshot(UUID attemptId) {
        try {
            String cached = redis.opsForValue().get(snapKey(attemptId));
            if (cached != null) {
                return Optional.of(json.readValue(cached, SnapshotContent.class));
            }
        } catch (RuntimeException e) {
            log.warn("snap cache unavailable, reading PostgreSQL ({})", e.getClass().getSimpleName());
        }
        Optional<SnapshotContent> stored = dao.snapshot(attemptId)
                .map(row -> json.readValue(row.content(), SnapshotContent.class));
        stored.ifPresent(content -> cacheSnapshot(attemptId, content, REFILL_TTL));
        return stored;
    }

    void cacheSnapshot(UUID attemptId, SnapshotContent content, Duration ttl) {
        if (ttl.isNegative() || ttl.isZero()) {
            return;
        }
        try {
            redis.opsForValue().set(snapKey(attemptId), json.writeValueAsString(content), ttl);
        } catch (RuntimeException e) {
            log.warn("snap cache write skipped ({})", e.getClass().getSimpleName());
        }
    }

    /** Student-safe content only (PRD QB-6); immutable versions, so a 24 h TTL is safe. */
    void cacheQuestionView(StudentQuestionView view) {
        try {
            redis.opsForValue().set(qvKey(view.questionVersionId()), json.writeValueAsString(view), QUESTION_VIEW_TTL);
        } catch (RuntimeException e) {
            log.warn("qv cache write skipped ({})", e.getClass().getSimpleName());
        }
    }

    public Optional<StudentQuestionView> cachedQuestionView(UUID questionVersionId) {
        try {
            String cached = redis.opsForValue().get(qvKey(questionVersionId));
            return cached == null ? Optional.empty() : Optional.of(json.readValue(cached, StudentQuestionView.class));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * Student-safe views for the given versions: one Redis MGET, misses filled from assessment and re-cached
     * (PRD F1: a section fetch costs no PostgreSQL round trip when warm).
     */
    public Map<UUID, StudentQuestionView> questionViews(Collection<UUID> questionVersionIds) {
        List<UUID> ids = List.copyOf(new LinkedHashSet<>(questionVersionIds));
        Map<UUID, StudentQuestionView> views = new HashMap<>();
        try {
            List<String> cached = redis.opsForValue().multiGet(ids.stream().map(SnapshotStore::qvKey).toList());
            for (int i = 0; cached != null && i < ids.size(); i++) {
                if (cached.get(i) != null) {
                    views.put(ids.get(i), json.readValue(cached.get(i), StudentQuestionView.class));
                }
            }
        } catch (RuntimeException e) {
            log.warn("qv cache unavailable, reading assessment ({})", e.getClass().getSimpleName());
        }
        List<UUID> missing = new ArrayList<>(ids.stream().filter(id -> !views.containsKey(id)).toList());
        if (!missing.isEmpty()) {
            for (StudentQuestionView view : content.studentViews(missing)) {
                views.put(view.questionVersionId(), view);
                cacheQuestionView(view);
            }
        }
        return views;
    }

    public StudentQuestionView questionView(UUID questionVersionId) {
        return Objects.requireNonNull(questionViews(List.of(questionVersionId)).get(questionVersionId),
                () -> "No question version " + questionVersionId);
    }

    static String snapKey(UUID attemptId) {
        return "snap:" + attemptId;
    }

    static String qvKey(UUID questionVersionId) {
        return "qv:" + questionVersionId;
    }
}
