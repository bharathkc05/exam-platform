package com.examplatform.shared.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestCorrelationFilterTest {

    private static final String ATTEMPT = "0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b";
    private static final String EXAM = "0190a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5c";

    private final RequestCorrelationFilter filter = new RequestCorrelationFilter();

    private Map<String, String> mdcDuring(String uri, String requestIdHeader) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        if (requestIdHeader != null) {
            request.addHeader(RequestCorrelationFilter.HEADER, requestIdHeader);
        }
        Map<String, String> seen = new HashMap<>();
        filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            for (String key : new String[] {"requestId", "attemptId", "examId"}) {
                if (MDC.get(key) != null) {
                    seen.put(key, MDC.get(key));
                }
            }
        });
        return seen;
    }

    @Test
    @DisplayName("NFR-11: attempt and exam requests log their attemptId / examId with the requestId")
    void pathIdsInMdc() throws Exception {
        assertThat(mdcDuring("/api/attempts/" + ATTEMPT + "/answers/i1", null))
                .containsEntry("attemptId", ATTEMPT).doesNotContainKey("examId").containsKey("requestId");
        assertThat(mdcDuring("/api/exams/" + EXAM.toUpperCase(), null)).containsEntry("examId", EXAM);
        assertThat(mdcDuring("/api/proctor/exams/" + EXAM + "/attempts/" + ATTEMPT + "/pause", null))
                .containsEntry("examId", EXAM).containsEntry("attemptId", ATTEMPT);
    }

    @Test
    @DisplayName("NFR-11: non-UUID path segments and forged request IDs never reach the logs; the MDC is cleared after the request")
    void onlySafeValues() throws Exception {
        assertThat(mdcDuring("/api/attempts/not-a-uuid%0Afake/state", "bad id\nforged"))
                .doesNotContainKey("attemptId")
                .hasEntrySatisfying("requestId", id -> assertThat(id).doesNotContain("forged"));
        assertThat(mdcDuring("/api/attempts/" + ATTEMPT, "client-req-12345")).containsEntry("requestId", "client-req-12345");
        assertThat(MDC.get("requestId")).isNull();
        assertThat(MDC.get("attemptId")).isNull();
        assertThat(MDC.get("examId")).isNull();
    }
}
