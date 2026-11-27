package com.examplatform.audit.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class HashChainTest {

    private static HashChain.Entry entry(long seq, String details) {
        return new HashChain.Entry(seq, UUID.fromString("00000000-0000-7000-8000-000000000001"),
                Instant.parse("2026-12-01T10:00:00.123Z"), null, "SYSTEM", "EXAM_PUBLISHED", "Exam",
                UUID.fromString("00000000-0000-7000-8000-000000000002"), null, null, "10.0.0.1", null, details);
    }

    @Test
    @DisplayName("AUD-2: each hash covers the previous hash, so changing or reordering any entry changes every later hash")
    void chaining() {
        byte[] first = HashChain.next(HashChain.genesis(), entry(1, "{}"));
        byte[] second = HashChain.next(first, entry(2, "{}"));

        assertThat(first).hasSize(32);
        assertThat(HashChain.next(HashChain.genesis(), entry(1, "{\"a\":1}"))).isNotEqualTo(first);
        assertThat(HashChain.next(HashChain.genesis(), entry(2, "{}"))).as("sequence is part of the hash").isNotEqualTo(first);
        assertThat(HashChain.next(HashChain.next(HashChain.genesis(), entry(1, "{\"x\":true}")), entry(2, "{}")))
                .isNotEqualTo(second);
        assertThat(HashChain.matches(HashChain.next(first, entry(2, "{}")), second)).isTrue();
        assertThat(HashChain.genesis()).containsOnly(0);
    }

    @Test
    @DisplayName("AUD-2: canonical details hash the same before storage and after a jsonb round trip")
    void canonicalJson() {
        Map<String, Object> written = new LinkedHashMap<>();
        written.put("zeta", 1);
        written.put("alpha", List.of("x", true, Map.of("b", 2, "a", "q\"uote")));
        written.put("amount", new BigDecimal("1.50"));
        Map<String, Object> readBack = new LinkedHashMap<>();
        readBack.put("amount", 1.5);
        readBack.put("alpha", List.of("x", true, Map.of("a", "q\"uote", "b", 2L)));
        readBack.put("zeta", 1L);

        assertThat(CanonicalJson.of(written)).isEqualTo(CanonicalJson.of(readBack))
                .isEqualTo("{\"alpha\":[\"x\",true,{\"a\":\"q\\\"uote\",\"b\":2}],\"amount\":1.5,\"zeta\":1}");
        assertThat(CanonicalJson.of(Map.of())).isEqualTo("{}");
    }
}
