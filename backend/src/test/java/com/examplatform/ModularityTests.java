package com.examplatform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/** ARCHITECTURE §2.4: module boundaries are verified on every build and must never be disabled. */
class ModularityTests {

    static final ApplicationModules modules = ApplicationModules.of(ExamPlatformApplication.class);

    @Test
    @DisplayName("AD-6/AD-7: modules respect boundaries (no cycles, no internal access, allowed dependencies only)")
    void modulesRespectBoundaries() {
        modules.verify();
    }

    @Test
    @DisplayName("ARCHITECTURE §2.1: exactly the seven documented modules exist")
    void documentedModulesExist() {
        assertThat(modules.stream().map(ApplicationModule::getIdentifier).map(Object::toString))
                .containsExactlyInAnyOrder("shared", "identity", "assessment", "delivery", "proctoring", "execution", "audit");
    }

    @Test
    @DisplayName("AD-17: module documentation renders")
    void writeDocumentation() {
        new Documenter(modules)
                .writeModulesAsPlantUml()
                .writeIndividualModulesAsPlantUml()
                .writeModuleCanvases();
    }
}
