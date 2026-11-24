package com.examplatform;

import static com.tngtech.archunit.base.DescribedPredicate.describe;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.properties.CanBeAnnotated.Predicates.annotatedWith;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.persistence.Entity;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RestController;

/**
 * ArchUnit complements to {@code ApplicationModules.verify()} (ARCHITECTURE §2.4, CLAUDE.md §4/§5). Rules whose
 * subjects do not exist yet are allowed to be empty; they bind as soon as the first matching class appears.
 */
class ArchitectureRulesTest {

    private static final String ROOT = "com.examplatform";
    private static final List<String> BUSINESS_MODULES =
            List.of("identity", "assessment", "delivery", "proctoring", "execution", "audit");

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(ROOT);

    @Test
    @DisplayName("ARCH §2.4 rule 1 / invariant 9: no module touches another module's persistence or entities")
    void noForeignPersistenceOrEntities() {
        for (String module : BUSINESS_MODULES) {
            String pkg = ROOT + "." + module + "..";
            ArchRule rule = noClasses().that().resideOutsideOfPackage(pkg)
                    .should().dependOnClassesThat(resideInAPackage(ROOT + "." + module + ".persistence..")
                            .or(resideInAPackage(pkg).and(annotatedWith(Entity.class))))
                    .allowEmptyShould(true)
                    .because("modules communicate only through *.api facades and shared.events (invariant 9)");
            rule.check(CLASSES);
        }
    }

    @Test
    @DisplayName("ARCH §2.4 rule 2: *.api types expose DTOs only, never domain or persistence types")
    void apiPackagesExposeDtosOnly() {
        noClasses().that().resideInAPackage(ROOT + ".*.api..")
                .should().dependOnClassesThat().resideInAnyPackage("..domain..", "..persistence..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }

    @Test
    @DisplayName("ARCH §2.4 rule 3 / QB-6: no REST controller depends on assessment domain types (answer-key leakage guard)")
    void controllersNeverExposeAssessmentDomain() {
        noClasses().that().areAnnotatedWith(RestController.class)
                .should().dependOnClassesThat().resideInAPackage(ROOT + ".assessment.domain..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }

    @Test
    @DisplayName("ARCH §2.4 rule 4: integration-event contracts are records depending only on java.* and shared.events")
    void eventContractsArePlainRecords() {
        String events = ROOT + ".shared.events..";
        classes().that().resideInAPackage(events)
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", events)
                .check(CLASSES);
        classes().that().resideInAPackage(events).and().areTopLevelClasses().and().areNotInterfaces()
                .and().doNotHaveSimpleName("Topics")
                .should().haveModifier(com.tngtech.archunit.core.domain.JavaModifier.FINAL)
                .andShould(com.tngtech.archunit.lang.conditions.ArchConditions.be(
                        describe("records", JavaClass::isRecord)))
                .check(CLASSES);
    }

    @Test
    @DisplayName("ARCH §2.4 rule 5 / invariant 7: only shared.outbox writes infra.outbox_events")
    void onlyOutboxWritesOutboxTable() {
        Path sources = Path.of("src", "main", "java");
        Path outboxPackage = sources.resolve(Path.of("com", "examplatform", "shared", "outbox"));
        try (Stream<Path> files = Files.walk(sources)) {
            List<Path> offenders = files
                    .filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !p.startsWith(outboxPackage))
                    .filter(p -> read(p).contains("infra.outbox_events"))
                    .toList();
            assertThat(offenders).as("classes referencing infra.outbox_events outside shared.outbox").isEmpty();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("Invariant 7: KafkaTemplate is used only by the outbox relay (code.run.requested is added in P3)")
    void kafkaTemplateOnlyInOutbox() {
        noClasses().that().resideOutsideOfPackage(ROOT + ".shared.outbox..")
                .should().dependOnClassesThat().areAssignableTo(KafkaTemplate.class)
                .check(CLASSES);
    }

    @Test
    @DisplayName("AD-9: STOMP pushes go only through WsFanout")
    void simpMessagingTemplateOnlyInMessaging() {
        noClasses().that().resideOutsideOfPackage(ROOT + ".shared.messaging..")
                .should().dependOnClassesThat().areAssignableTo(SimpMessagingTemplate.class)
                .check(CLASSES);
    }

    @Test
    @DisplayName("CLAUDE.md §5: time comes from the injected Clock, never from now()")
    void noDirectNowCalls() {
        noClasses().should().callMethod(Instant.class, "now")
                .orShould().callMethod(LocalDateTime.class, "now")
                .orShould().callMethod(LocalDate.class, "now")
                .orShould().callMethod(OffsetDateTime.class, "now")
                .orShould().callMethod(ZonedDateTime.class, "now")
                .check(CLASSES);
        noClasses().that().doNotHaveFullyQualifiedName(ROOT + ".shared.time.ClockProvider")
                .should().callMethod(Clock.class, "systemUTC")
                .orShould().callMethod(Clock.class, "systemDefaultZone")
                .check(CLASSES);
    }

    @Test
    @DisplayName("CLAUDE.md §5: constructor injection only")
    void noFieldInjection() {
        noFields().should().beAnnotatedWith(Autowired.class).check(CLASSES);
    }

    @Test
    @DisplayName("CLAUDE.md §5: @Transactional never on controllers")
    void noTransactionalControllers() {
        noClasses().that().areAnnotatedWith(RestController.class)
                .should().beAnnotatedWith(Transactional.class)
                .allowEmptyShould(true)
                .check(CLASSES);
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods()
                .that().areDeclaredInClassesThat().areAnnotatedWith(RestController.class)
                .should().beAnnotatedWith(Transactional.class)
                .allowEmptyShould(true)
                .check(CLASSES);
    }

    @Test
    @DisplayName("CLAUDE.md §5: domain packages carry no Spring stereotypes")
    void domainIsFrameworkFree() {
        noClasses().that().resideInAPackage(ROOT + ".*.domain..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "org.springframework.stereotype..", "org.springframework.context..",
                        "org.springframework.beans..", "org.springframework.transaction..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
