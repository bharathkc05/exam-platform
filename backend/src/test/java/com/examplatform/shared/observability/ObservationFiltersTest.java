package com.examplatform.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ObservationFiltersTest {

    private final ObservationRegistry registry = ObservationRegistry.create();

    @BeforeEach
    void setUp() {
        ObservationFilters filters = new ObservationFilters();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("registry", registry);
        registry.observationConfig()
                .observationHandler(new ObservationHandler<>() {
                    @Override
                    public boolean supportsContext(Observation.Context context) {
                        return true;
                    }
                })
                .observationPredicate(filters.noActuatorObservations())
                .observationPredicate(filters.childOnlyObservations(beans.getBeanProvider(ObservationRegistry.class)));
    }

    private Observation server(String uri) {
        var context = new ServerRequestObservationContext(new MockHttpServletRequest("GET", uri),
                new MockHttpServletResponse());
        return Observation.createNotStarted("http.server.requests", () -> context, registry);
    }

    @Test
    @DisplayName("NFR-11 / §7.4: health checks and scrapes are not traced; API requests are")
    void actuatorNotObserved() {
        assertThat(server("/actuator/health/readiness").isNoop()).isTrue();
        assertThat(server("/actuator/prometheus").isNoop()).isTrue();
        assertThat(server("/api/attempts/x/answers/i1").isNoop()).isFalse();
    }

    @Test
    @DisplayName("NFR-11 / §7.4: Redis and security steps are traced only inside a request, job or listener")
    void childOnlyWithoutParentDropped() {
        assertThat(Observation.createNotStarted("lettuce", registry).isNoop()).isTrue();
        assertThat(Observation.createNotStarted("spring.security.filterchains", registry).isNoop()).isTrue();
        assertThat(Observation.createNotStarted("tasks.scheduled.execution", registry).isNoop()).isFalse();

        Observation request = server("/api/attempts/x/state").start();
        Observation.Scope scope = request.openScope();
        try {
            assertThat(Observation.createNotStarted("lettuce", registry).isNoop()).isFalse();
            assertThat(Observation.createNotStarted("spring.security.filterchains", registry).isNoop()).isFalse();
        } finally {
            scope.close();
            request.stop();
        }
    }
}
