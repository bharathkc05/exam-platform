package com.examplatform.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.examplatform.delivery.application.SnapshotService;
import com.examplatform.delivery.application.SnapshotStore;
import com.examplatform.delivery.domain.attempt.SnapshotContent;
import com.examplatform.shared.security.Role;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.JsonNode;

/** PRD SNP-1..4, SNP-6, EXM-6, F2, F8, F22 and P1 acceptance criteria 1-2. */
class SnapshotGenerationIT extends DeliveryItSupport {

    @Autowired SnapshotService snapshots;
    @Autowired SnapshotStore store;
    @Autowired StringRedisTemplate redis;

    private record Published(Actor examiner, UUID exam, UUID paper, UUID cohort, List<UUID> students) {
    }

    private Published publishedExam(int students) throws Exception {
        Actor examiner = user(Role.EXAMINER);
        UUID paper = paper(examiner, 6, 3);
        List<UUID> members = new ArrayList<>();
        for (int i = 0; i < students; i++) {
            members.add(student(0, false));
        }
        UUID cohort = cohort(members);
        UUID exam = createExam(examiner, examBody(paper, List.of(cohort), List.of()));
        api.post("/api/exams/" + exam + "/publish", examiner.session()).andExpect(status().isOk());
        return new Published(examiner, exam, paper, cohort, members);
    }

    private List<UUID> attemptIds(UUID exam) {
        return jdbc.sql("SELECT id FROM delivery.exam_attempts WHERE exam_id = :e ORDER BY id")
                .param("e", exam).query(UUID.class).list();
    }

    @Test
    @DisplayName("P1-AC1 / SNP-1/SNP-3: one snapshot per candidate, no repeats, recorded seed; re-running adds none")
    void onePerCandidateIdempotent() throws Exception {
        Published p = publishedExam(5);

        assertThat(snapshots.generateFor(p.exam(), clock.instant())).isEqualTo(5);
        assertThat(snapshots.generateFor(p.exam(), clock.instant())).isZero();

        for (UUID attempt : attemptIds(p.exam())) {
            SnapshotContent content = store.snapshot(attempt).orElseThrow();
            List<UUID> questions = content.sections().stream().flatMap(s -> s.items().stream())
                    .map(SnapshotContent.Item::questionVersionId).toList();
            assertThat(questions).hasSize(4).doesNotHaveDuplicates();
        }
        assertThat(jdbc.sql("SELECT count(DISTINCT seed) FROM delivery.paper_snapshots WHERE exam_id = :e")
                .param("e", p.exam()).query(Long.class).single()).isEqualTo(5);
        api.get("/api/exams/" + p.exam() + "/snapshot-job", p.examiner().session())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.total").value(5))
                .andExpect(jsonPath("$.generated").value(5))
                .andExpect(jsonPath("$.failed").value(0));
        assertThat(outboxCount("audit.trail.immutable", p.exam(), "payload -> 'payload' ->> 'action'",
                "SNAPSHOTS_GENERATED")).isEqualTo(1);
    }

    @Test
    @DisplayName("P1-AC2 / SNP-4: candidates get different orders and opaque option IDs; stable IDs never appear")
    void randomizationAndOpaqueIds() throws Exception {
        Published p = publishedExam(6);
        snapshots.generateFor(p.exam(), clock.instant());

        Set<List<UUID>> orders = new HashSet<>();
        Set<String> opaque = new HashSet<>();
        for (UUID attempt : attemptIds(p.exam())) {
            SnapshotContent content = store.snapshot(attempt).orElseThrow();
            orders.add(content.sections().get(1).items().stream().map(SnapshotContent.Item::questionVersionId).toList());
            content.sections().get(1).items().forEach(item -> {
                assertThat(item.optionOrder()).hasSize(3);
                assertThat(item.opaqueToStable().values()).allMatch(stable -> stable.matches("o[a-z0-9]{8}"));
                assertThat(item.optionOrder()).noneMatch(id -> id.matches("o[a-z0-9]{8}"));
                opaque.addAll(item.optionOrder());
            });
        }
        assertThat(orders).hasSizeGreaterThan(1);
        assertThat(opaque).hasSize(6 * 3 * 3);
    }

    @Test
    @DisplayName("ARCH §5.3 / F8: snapshots and student question views are cached; reads fall back to PostgreSQL")
    void caching() throws Exception {
        Published p = publishedExam(1);
        snapshots.generateFor(p.exam(), clock.instant());
        UUID attempt = attemptIds(p.exam()).getFirst();

        assertThat(redis.hasKey("snap:" + attempt)).isTrue();
        assertThat(redis.getExpire("snap:" + attempt)).isGreaterThan(2 * 3600L);
        SnapshotContent content = store.snapshot(attempt).orElseThrow();
        UUID question = content.questionVersionIds().getFirst();
        assertThat(store.cachedQuestionView(question)).hasValueSatisfying(v ->
                assertThat(json.writeValueAsString(v)).doesNotContain("correct"));

        redis.delete("snap:" + attempt);
        assertThat(store.snapshot(attempt)).contains(content);
        assertThat(redis.hasKey("snap:" + attempt)).as("re-warmed").isTrue();
    }

    @Test
    @DisplayName("EXM-6 / F22: a student added to the cohort after publish gets an attempt and snapshot on the next pass")
    void lateCohortJoiner() throws Exception {
        Published p = publishedExam(2);
        snapshots.generateFor(p.exam(), clock.instant());
        UUID late = student(0, false);
        addToCohort(p.cohort(), late);

        assertThat(snapshots.generateFor(p.exam(), clock.instant())).isEqualTo(1);

        JsonNode candidates = read(api.get("/api/exams/" + p.exam() + "/candidates", p.examiner().session()));
        assertThat(candidates).hasSize(3);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM delivery.paper_snapshots s JOIN delivery.exam_attempts a ON a.id = s.attempt_id
                         WHERE a.user_id = :u
                        """).param("u", late).query(Long.class).single()).isEqualTo(1);
    }

    @Test
    @DisplayName("SNP-3 / F2: failures are recorded with reasons, block those candidates, and are retried on request")
    void failuresAndRetry() throws Exception {
        Published p = publishedExam(2);
        List<UUID[]> removed = jdbc.sql("""
                        SELECT m.paper_item_id, m.question_id FROM assessment.paper_pool_members m
                          JOIN assessment.paper_items i ON i.id = m.paper_item_id
                          JOIN assessment.paper_sections s ON s.id = i.section_id
                         WHERE s.paper_id = :paper
                        """).param("paper", p.paper())
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).list();
        jdbc.sql("DELETE FROM assessment.paper_pool_members WHERE paper_item_id = :item")
                .param("item", removed.getFirst()[0]).update();

        assertThat(snapshots.generateFor(p.exam(), clock.instant())).isZero();
        api.get("/api/exams/" + p.exam() + "/snapshot-job", p.examiner().session())
                .andExpect(jsonPath("$.status").value("PARTIAL_FAILURE"))
                .andExpect(jsonPath("$.failed").value(2))
                .andExpect(jsonPath("$.failures[0].reason").value(org.hamcrest.Matchers.containsString("PoolExhausted")));
        assertThat(snapshots.generateFor(p.exam(), clock.instant())).as("blocked until retry").isZero();

        for (UUID[] row : removed) {
            jdbc.sql("INSERT INTO assessment.paper_pool_members (paper_item_id, question_id) VALUES (:i, :q)")
                    .param("i", row[0]).param("q", row[1]).update();
        }
        api.post("/api/exams/" + p.exam() + "/snapshot-job/retry", p.examiner().session())
                .andExpect(status().isOk()).andExpect(jsonPath("$.failed").value(0));
        assertThat(snapshots.generateFor(p.exam(), clock.instant())).isEqualTo(2);
        api.get("/api/exams/" + p.exam() + "/snapshot-job", p.examiner().session())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }
}
