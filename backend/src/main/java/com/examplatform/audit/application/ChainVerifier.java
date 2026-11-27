package com.examplatform.audit.application;

import com.examplatform.audit.domain.CanonicalJson;
import com.examplatform.audit.domain.HashChain;
import com.examplatform.audit.persistence.AuditDao;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * PRD AUD-2 "verify chain": walks every row in sequence order, recomputes each hash from the previous one and the
 * stored content, and reports the first break: an edited row, a missing or reordered row, or a head that does not
 * match the last row. It verifies up to the head read at the start, in one REPEATABLE READ snapshot, so rows the
 * audit writer appends meanwhile are checked next time instead of being reported as a break.
 */
@Service
public class ChainVerifier {

    static final int PAGE = 1_000;

    /** {@code firstBrokenSeq} is null when the whole chain verifies. */
    public record Report(boolean valid, long rowsChecked, Long firstBrokenSeq, String problem, long headSeq) {
    }

    private final AuditDao dao;
    private final JsonMapper json;

    ChainVerifier(AuditDao dao, JsonMapper json) {
        this.dao = dao;
        this.json = json;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report verify() {
        AuditDao.Head head = dao.head();
        byte[] expectedPrev = HashChain.genesis();
        long expectedSeq = 1;
        long checked = 0;
        while (expectedSeq <= head.lastSeq()) {
            List<AuditDao.Row> page = dao.page(expectedSeq - 1, PAGE);
            if (page.isEmpty()) {
                break;
            }
            for (AuditDao.Row row : page) {
                if (row.seq() > head.lastSeq()) {
                    break;
                }
                if (row.seq() != expectedSeq) {
                    return new Report(false, checked, expectedSeq, "Row " + expectedSeq + " is missing", head.lastSeq());
                }
                if (!HashChain.matches(expectedPrev, row.prevHash())) {
                    return new Report(false, checked, row.seq(), "Previous-hash link is broken", head.lastSeq());
                }
                byte[] recomputed = HashChain.next(expectedPrev, entry(row));
                if (!HashChain.matches(recomputed, row.hash())) {
                    return new Report(false, checked, row.seq(), "Row content does not match its hash", head.lastSeq());
                }
                expectedPrev = row.hash();
                expectedSeq++;
                checked++;
            }
        }
        if (head.lastSeq() != expectedSeq - 1 || !HashChain.matches(head.lastHash(), expectedPrev)) {
            return new Report(false, checked, expectedSeq, "The chain head does not match the last row", head.lastSeq());
        }
        return new Report(true, checked, null, null, head.lastSeq());
    }

    private HashChain.Entry entry(AuditDao.Row row) {
        Object details = row.detailsJson() == null ? Map.of() : json.readValue(row.detailsJson(), Object.class);
        return new HashChain.Entry(row.seq(), row.eventId(), row.occurredAt(), row.actorId(), row.actorRole(),
                row.action(), row.targetType(), row.targetId(), row.examId(), row.attemptId(), row.ip(), row.reason(),
                CanonicalJson.of(details));
    }
}
