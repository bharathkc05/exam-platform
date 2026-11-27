package com.examplatform.audit.application;

import com.examplatform.audit.persistence.AuditDao;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** {@code GET /api/admin/audit} (ARCHITECTURE §6.2): newest first, keyset-paginated by sequence number. */
@Service
public class AuditQueryService {

    static final int MAX_LIMIT = 100;

    public record Entry(long seq, UUID eventId, Instant occurredAt, Instant recordedAt, UUID actorId, String actorRole,
                        String action, String targetType, UUID targetId, UUID examId, UUID attemptId, String ip,
                        String reason, JsonNode details) {
    }

    public record Page(List<Entry> items, Long nextBeforeSeq) {
        public Page {
            items = List.copyOf(items);
        }
    }

    private final AuditDao dao;
    private final JsonMapper json;

    AuditQueryService(AuditDao dao, JsonMapper json) {
        this.dao = dao;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public Page search(UUID examId, UUID actorId, UUID targetId, String action, Instant from, Instant to, Long beforeSeq,
                       Integer limit) {
        int size = limit == null ? 50 : Math.max(1, Math.min(MAX_LIMIT, limit));
        List<AuditDao.Row> rows = dao.search(new AuditDao.Filter(examId, actorId, targetId, action, from, to, beforeSeq,
                size));
        List<Entry> items = rows.stream().map(r -> new Entry(r.seq(), r.eventId(), r.occurredAt(), r.recordedAt(),
                r.actorId(), r.actorRole(), r.action(), r.targetType(), r.targetId(), r.examId(), r.attemptId(), r.ip(),
                r.reason(), json.readTree(r.detailsJson()))).toList();
        return new Page(items, rows.size() == size ? rows.getLast().seq() : null);
    }
}
