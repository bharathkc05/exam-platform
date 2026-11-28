package com.examplatform.shared.observability;

import io.micrometer.observation.ObservationPredicate;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

/**
 * Keeps traces about candidates and staff, not infrastructure chatter (ARCHITECTURE §7.4, AD-25):
 * <ul>
 *   <li>{@code /actuator} requests (Docker and proxy health checks every few seconds, Prometheus scrapes) are not
 *       observed at all;</li>
 *   <li>Redis commands and Spring Security steps are observed only inside a request, job or listener. On their own
 *       (a dropped actuator request, background heartbeats) they would each become a one-span root trace.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
class ObservationFilters {

    static final List<String> CHILD_ONLY_PREFIXES = List.of("lettuce", "spring.security.");

    @Bean
    ObservationPredicate noActuatorObservations() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext server
                && server.getCarrier() != null
                && server.getCarrier().getRequestURI() != null
                && server.getCarrier().getRequestURI().startsWith("/actuator"));
    }

    @Bean
    ObservationPredicate childOnlyObservations(ObjectProvider<ObservationRegistry> registry) {
        return (name, context) -> CHILD_ONLY_PREFIXES.stream().noneMatch(name::startsWith)
                || registry.getObject().getCurrentObservation() != null;
    }
}
