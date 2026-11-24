package com.examplatform.shared.persistence;

import org.hibernate.cfg.MappingSettings;
import org.hibernate.type.format.jackson.Jackson3JsonFormatMapper;
import org.springframework.boot.hibernate.autoconfigure.HibernatePropertiesCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * AD-15: JSONB columns ({@code @JdbcTypeCode(SqlTypes.JSON)}) are (de)serialized by the Spring-managed Jackson 3
 * {@link JsonMapper}, so polymorphic payloads round-trip with exactly one Jackson configuration. Without this,
 * Hibernate would pick whichever Jackson it finds first on the classpath (Jackson 2 is present transitively).
 */
@Configuration(proxyBeanMethods = false)
class JsonPersistenceConfig {

    @Bean
    HibernatePropertiesCustomizer jsonFormatMapperCustomizer(JsonMapper jsonMapper) {
        return properties -> properties.put(MappingSettings.JSON_FORMAT_MAPPER, new Jackson3JsonFormatMapper(jsonMapper));
    }
}
