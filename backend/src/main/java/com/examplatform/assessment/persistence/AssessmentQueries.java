package com.examplatform.assessment.persistence;

import com.examplatform.assessment.api.Difficulty;
import com.examplatform.assessment.api.QuestionStatus;
import com.examplatform.assessment.api.QuestionType;
import com.examplatform.assessment.domain.paper.QuestionRef;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Read-side and pool queries over the assessment schema. Option IDs are extracted in SQL so these reads never load
 * answer keys into memory.
 */
@Repository
public class AssessmentQueries {

    /** Types that can be placed on a paper in P1. */
    public static final Set<String> P1_TYPES = Set.of("MCQ_SINGLE", "MCQ_MULTI", "TRUE_FALSE", "FILL_BLANK");

    private static final String REF_COLUMNS = """
            q.id, q.lineage_id, q.type, q.status,
            CASE WHEN q.payload->>'kind' = 'MCQ'
                 THEN ARRAY(SELECT o->>'id' FROM jsonb_array_elements(q.payload->'options') WITH ORDINALITY AS e(o, n) ORDER BY n)
            END AS option_ids
            """;

    public record QuestionRow(UUID id, UUID lineageId, int versionNo, UUID bankId, QuestionType type,
                              QuestionStatus status, boolean current, String stem, Difficulty difficulty,
                              List<String> tags, Instant createdAt) {
    }

    private final JdbcClient jdbc;

    public AssessmentQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Refs of the given versions that exist, by version ID. */
    public Map<UUID, QuestionRef> refs(Collection<UUID> versionIds) {
        if (versionIds.isEmpty()) {
            return Map.of();
        }
        return jdbc.sql("SELECT " + REF_COLUMNS + " FROM assessment.questions q WHERE q.id IN (:ids)")
                .param("ids", Set.copyOf(versionIds))
                .query((rs, n) -> ref(rs))
                .list().stream()
                .collect(Collectors.toMap(QuestionRef::versionId, Function.identity()));
    }

    /**
     * Current published P1 questions of a bank carrying every tag in {@code tagsAll} and, if given, the difficulty
     * (PRD PAP-2). Ordered by ID so results are stable.
     */
    public List<QuestionRef> poolCandidates(UUID bankId, List<String> tagsAll, Difficulty difficulty) {
        return jdbc.sql("SELECT " + REF_COLUMNS + """
                         FROM assessment.questions q
                        WHERE q.bank_id = :bankId
                          AND q.status = 'PUBLISHED' AND q.is_current
                          AND q.type IN (:types)
                          AND q.tags @> CAST(:tags AS text[])
                          AND (CAST(:difficulty AS text) IS NULL OR q.difficulty = CAST(:difficulty AS text))
                        ORDER BY q.id
                        """)
                .param("bankId", bankId)
                .param("types", P1_TYPES)
                .param("tags", tagsAll.toArray(String[]::new))
                .param("difficulty", difficulty == null ? null : difficulty.name())
                .query((rs, n) -> ref(rs))
                .list();
    }

    /** AD-14: materializes the candidate set of one POOL item at freeze. */
    public void insertPoolMembers(UUID paperItemId, Collection<UUID> questionIds) {
        for (UUID questionId : questionIds) {
            jdbc.sql("INSERT INTO assessment.paper_pool_members (paper_item_id, question_id) VALUES (:item, :question)")
                    .param("item", paperItemId)
                    .param("question", questionId)
                    .update();
        }
    }

    /** The frozen candidate sets of the given POOL items, in a stable order. */
    public Map<UUID, List<QuestionRef>> frozenPoolMembers(Collection<UUID> paperItemIds) {
        Map<UUID, List<QuestionRef>> members = new LinkedHashMap<>();
        if (paperItemIds.isEmpty()) {
            return members;
        }
        jdbc.sql("SELECT m.paper_item_id, " + REF_COLUMNS + """
                         FROM assessment.paper_pool_members m
                         JOIN assessment.questions q ON q.id = m.question_id
                        WHERE m.paper_item_id IN (:items)
                        ORDER BY m.paper_item_id, q.id
                        """)
                .param("items", Set.copyOf(paperItemIds))
                .query((rs, n) -> Map.entry(rs.getObject("paper_item_id", UUID.class), ref(rs)))
                .list()
                .forEach(entry -> members.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).add(entry.getValue()));
        return members;
    }

    /** Keyset page of a bank's question versions, ordered by ID (UUIDv7, so roughly by creation). */
    public List<QuestionRow> listQuestions(UUID bankId, QuestionStatus status, QuestionType type, String tag,
                                           Boolean currentOnly, String search, UUID after, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, lineage_id, version_no, bank_id, type, status, is_current, stem, difficulty, tags, created_at
                  FROM assessment.questions WHERE bank_id = :bankId
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("bankId", bankId);
        if (status != null) {
            sql.append(" AND status = :status");
            params.put("status", status.name());
        }
        if (type != null) {
            sql.append(" AND type = :type");
            params.put("type", type.name());
        }
        if (tag != null && !tag.isBlank()) {
            sql.append(" AND tags @> CAST(:tags AS text[])");
            params.put("tags", new String[] {tag.strip().toLowerCase(Locale.ROOT)});
        }
        if (Boolean.TRUE.equals(currentOnly)) {
            sql.append(" AND (is_current OR status = 'DRAFT')");
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND stem ILIKE :q");
            params.put("q", "%" + search.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
        }
        if (after != null) {
            sql.append(" AND id > :after");
            params.put("after", after);
        }
        sql.append(" ORDER BY id LIMIT :limit");
        params.put("limit", limit);
        return jdbc.sql(sql.toString()).params(params).query((rs, n) -> new QuestionRow(
                rs.getObject("id", UUID.class),
                rs.getObject("lineage_id", UUID.class),
                rs.getInt("version_no"),
                rs.getObject("bank_id", UUID.class),
                QuestionType.valueOf(rs.getString("type")),
                QuestionStatus.valueOf(rs.getString("status")),
                rs.getBoolean("is_current"),
                rs.getString("stem"),
                Difficulty.valueOf(rs.getString("difficulty")),
                strings(rs.getArray("tags")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant())).list();
    }

    private static QuestionRef ref(ResultSet rs) throws SQLException {
        return new QuestionRef(
                rs.getObject("id", UUID.class),
                rs.getObject("lineage_id", UUID.class),
                QuestionType.valueOf(rs.getString("type")),
                QuestionStatus.valueOf(rs.getString("status")),
                strings(rs.getArray("option_ids")));
    }

    private static List<String> strings(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        try {
            return List.of((String[]) array.getArray());
        } finally {
            array.free();
        }
    }

    /**
     * PRD QB-8: titles of the papers that use a question of this bank (FIXED item, POOL drawing from it, or a frozen
     * pool member), plus grading overrides on its questions. Empty means the bank can be deleted.
     */
    public List<String> papersUsingBank(UUID bankId) {
        return jdbc.sql("""
                        SELECT DISTINCT p.title
                          FROM assessment.papers p
                          JOIN assessment.paper_sections s ON s.paper_id = p.id
                          JOIN assessment.paper_items i ON i.section_id = s.id
                         WHERE i.selection->>'bankId' = :bank
                            OR i.selection->>'questionId' IN (SELECT q.id::text FROM assessment.questions q WHERE q.bank_id = :bankId)
                            OR EXISTS (SELECT 1 FROM assessment.paper_pool_members m
                                        JOIN assessment.questions q ON q.id = m.question_id
                                       WHERE m.paper_item_id = i.id AND q.bank_id = :bankId)
                        UNION
                        SELECT 'a grading override' FROM assessment.grading_overrides g
                          JOIN assessment.questions q ON q.id = g.question_id WHERE q.bank_id = :bankId
                        ORDER BY 1
                        """)
                .param("bank", bankId.toString())
                .param("bankId", bankId)
                .query(String.class)
                .list();
    }

    /** Removes every version of every question in the bank (drafts first, so is_current/lineage order never matters). */
    public int deleteQuestionsOfBank(UUID bankId) {
        return jdbc.sql("DELETE FROM assessment.questions WHERE bank_id = :bankId").param("bankId", bankId).update();
    }
}
