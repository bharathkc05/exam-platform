package com.examplatform.audit.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.examplatform.audit.domain.CanonicalJson;
import com.examplatform.audit.domain.HashChain;
import com.examplatform.audit.persistence.AuditDao;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ChainVerifierTest {

    private static final Instant T = Instant.parse("2026-11-28T10:00:00Z");

    /** A valid chain of {@code n} rows. */
    private static List<AuditDao.Row> chain(int n) {
        List<AuditDao.Row> rows = new ArrayList<>();
        byte[] prev = HashChain.genesis();
        for (int seq = 1; seq <= n; seq++) {
            UUID eventId = UUID.randomUUID();
            HashChain.Entry entry = new HashChain.Entry(seq, eventId, T, null, "SYSTEM", "IT", "Test", null, null, null,
                    null, null, CanonicalJson.of(Map.of()));
            byte[] hash = HashChain.next(prev, entry);
            rows.add(new AuditDao.Row(seq, eventId, T, T, null, "SYSTEM", "IT", "Test", null, null, null, null, null,
                    "{}", prev, hash));
            prev = hash;
        }
        return rows;
    }

    /** The DAO as seen by a verification that took its head snapshot before later appends landed. */
    private static final class StaleHeadDao extends AuditDao {
        private final List<AuditDao.Row> rows;
        private final AuditDao.Head head;

        StaleHeadDao(List<AuditDao.Row> rows, int headSeq) {
            super(null);
            this.rows = rows;
            this.head = new AuditDao.Head(headSeq, rows.get(headSeq - 1).hash());
        }

        @Override
        public AuditDao.Head head() {
            return head;
        }

        @Override
        public List<AuditDao.Row> page(long afterSeq, int limit) {
            return rows.stream().filter(r -> r.seq() > afterSeq).limit(limit).toList();
        }
    }

    @Test
    @DisplayName("AUD-2: rows appended while verification runs are not reported as tampering; the chain is verified up to the head snapshot")
    void concurrentAppends() {
        ChainVerifier verifier = new ChainVerifier(new StaleHeadDao(chain(5), 3), JsonMapper.builder().build());
        ChainVerifier.Report report = verifier.verify();
        assertThat(report.valid()).as(report.problem()).isTrue();
        assertThat(report.rowsChecked()).isEqualTo(3);
        assertThat(report.headSeq()).isEqualTo(3);
    }

    @Test
    @DisplayName("AUD-2: a head pointing past the last stored row is still a break")
    void missingTail() {
        List<AuditDao.Row> rows = chain(3);
        AuditDao dao = new AuditDao(null) {
            @Override
            public AuditDao.Head head() {
                return new AuditDao.Head(4, new byte[32]);
            }

            @Override
            public List<AuditDao.Row> page(long afterSeq, int limit) {
                return rows.stream().filter(r -> r.seq() > afterSeq).limit(limit).toList();
            }
        };
        ChainVerifier.Report report = new ChainVerifier(dao, JsonMapper.builder().build()).verify();
        assertThat(report.valid()).isFalse();
        assertThat(report.problem()).contains("head");
    }
}
