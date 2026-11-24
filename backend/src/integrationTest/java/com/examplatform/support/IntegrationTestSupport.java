package com.examplatform.support;

import org.springframework.boot.test.context.SpringBootTest;

/** Boots the full application against the shared {@link InfrastructureContainers}; all ITs reuse one context. */
@SpringBootTest
public abstract class IntegrationTestSupport extends InfrastructureContainers {
}
