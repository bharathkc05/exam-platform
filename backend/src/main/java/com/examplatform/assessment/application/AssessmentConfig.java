package com.examplatform.assessment.application;

import com.examplatform.assessment.domain.validation.ValidatorRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class AssessmentConfig {

    /** PRD QB-3: one validator per payload type, dispatched exhaustively over the sealed payload hierarchy. */
    @Bean
    ValidatorRegistry validatorRegistry() {
        return ValidatorRegistry.standard();
    }
}
