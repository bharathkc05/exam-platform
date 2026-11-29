package com.examplatform.identity.persistence;

import com.examplatform.shared.security.Role;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Read-side queries over the identity schema that need no aggregate loading. */
@Repository
public class IdentityQueries {

    public record UserRow(UUID id, String email, String fullName, String externalId, Role role, String status,
                          int defaultExtraTimePct, boolean defaultAccessibilityMode, Instant createdAt,
                          String gender, String genderSelfDescribed, String contactNumber, String college,
                          boolean googleLinked, boolean hasPassword) {
    }

    public record CohortRow(UUID id, String code, String name, int memberCount, Instant createdAt) {
    }

    private static final String USER_COLUMNS = """
            SELECT id, email, full_name, external_id, role, status, default_extra_time_pct,
                   default_accessibility_mode, created_at, gender, gender_self_described, contact_number, college,
                   google_subject IS NOT NULL AS google_linked, password_hash IS NOT NULL AS has_password
              FROM identity.users
            """;

    private final JdbcClient jdbc;

    public IdentityQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Keyset page ordered by id (UUIDv7, so roughly by creation). Filters are optional. */
    public List<UserRow> listUsers(UUID after, Role role, String status, String search, int limit) {
        StringBuilder sql = new StringBuilder(USER_COLUMNS).append(" WHERE 1 = 1");
        Map<String, Object> params = new LinkedHashMap<>();
        if (after != null) {
            sql.append(" AND id > :after");
            params.put("after", after);
        }
        if (role != null) {
            sql.append(" AND role = :role");
            params.put("role", role.name());
        }
        if (status != null) {
            sql.append(" AND status = :status");
            params.put("status", status);
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (email ILIKE :q OR full_name ILIKE :q OR external_id ILIKE :q)");
            params.put("q", "%" + escapeLike(search.trim()) + "%");
        }
        sql.append(" ORDER BY id LIMIT :limit");
        params.put("limit", limit);
        return jdbc.sql(sql.toString()).params(params).query((rs, n) -> userRow(rs)).list();
    }

    public List<UserRow> usersByIds(Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql(USER_COLUMNS + " WHERE id IN (:ids)")
                .param("ids", Set.copyOf(ids))
                .query((rs, n) -> userRow(rs))
                .list();
    }

    public Optional<Instant> tokensValidAfter(UUID userId) {
        return jdbc.sql("SELECT tokens_valid_after FROM identity.users WHERE id = :id")
                .param("id", userId)
                .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant())
                .optional();
    }

    /** Of the given user IDs, those that may not join a cohort: unknown, non-STUDENT, deactivated or anonymized. */
    public Set<UUID> ineligibleCohortMembers(Collection<UUID> userIds) {
        if (userIds.isEmpty()) {
            return Set.of();
        }
        Set<UUID> requested = Set.copyOf(userIds);
        Set<UUID> eligible = jdbc.sql("""
                        SELECT id FROM identity.users
                         WHERE id IN (:ids) AND role = 'STUDENT' AND status IN ('INVITED', 'ACTIVE')
                        """)
                .param("ids", requested)
                .query(UUID.class)
                .set();
        return requested.stream().filter(id -> !eligible.contains(id)).collect(Collectors.toUnmodifiableSet());
    }

    /** Candidates of the given cohorts who can sit exams: INVITED or ACTIVE students. */
    public Set<UUID> eligibleCohortMembers(Collection<UUID> cohortIds) {
        if (cohortIds.isEmpty()) {
            return Set.of();
        }
        return jdbc.sql("""
                        SELECT DISTINCT m.user_id
                          FROM identity.cohort_members m
                          JOIN identity.users u ON u.id = m.user_id
                         WHERE m.cohort_id IN (:cohortIds)
                           AND u.role = 'STUDENT' AND u.status IN ('INVITED', 'ACTIVE')
                        """)
                .param("cohortIds", Set.copyOf(cohortIds))
                .query(UUID.class)
                .set();
    }

    public Set<UUID> existingCohorts(Collection<UUID> cohortIds) {
        if (cohortIds.isEmpty()) {
            return Set.of();
        }
        return jdbc.sql("SELECT id FROM identity.cohorts WHERE id IN (:ids)")
                .param("ids", Set.copyOf(cohortIds))
                .query(UUID.class)
                .set();
    }

    public List<CohortRow> listCohorts() {
        return jdbc.sql("""
                        SELECT c.id, c.code, c.name, c.created_at, count(m.user_id) AS members
                          FROM identity.cohorts c
                          LEFT JOIN identity.cohort_members m ON m.cohort_id = c.id
                         GROUP BY c.id
                         ORDER BY c.code
                        """)
                .query((rs, n) -> new CohortRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("code"),
                        rs.getString("name"),
                        rs.getInt("members"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    private static UserRow userRow(ResultSet rs) throws SQLException {
        return new UserRow(
                rs.getObject("id", UUID.class),
                rs.getString("email"),
                rs.getString("full_name"),
                rs.getString("external_id"),
                Role.valueOf(rs.getString("role")),
                rs.getString("status"),
                rs.getInt("default_extra_time_pct"),
                rs.getBoolean("default_accessibility_mode"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getString("gender"),
                rs.getString("gender_self_described"),
                rs.getString("contact_number"),
                rs.getString("college"),
                rs.getBoolean("google_linked"),
                rs.getBoolean("has_password"));
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
