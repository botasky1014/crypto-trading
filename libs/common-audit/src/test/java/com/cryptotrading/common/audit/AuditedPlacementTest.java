package com.cryptotrading.common.audit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cryptotrading.architecture.ArchitectureRules;
import com.cryptotrading.common.audit.samples.controller.AuditedController;
import com.cryptotrading.common.audit.samples.service.impl.AuditedServiceImpl;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

/** The ArchUnit rule names this annotation by its full name: a rename here must break this test. */
class AuditedPlacementTest {

    @Test
    void ruleRejectsTheRealAnnotationOutsideServiceImpl() {
        assertThatThrownBy(() -> ArchitectureRules.AUDITED_ONLY_IN_SERVICE_IMPL.check(
                        new ClassFileImporter().importClasses(AuditedController.class)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("AuditedController.cancel");
    }

    @Test
    void ruleAcceptsTheRealAnnotationInServiceImpl() {
        ArchitectureRules.AUDITED_ONLY_IN_SERVICE_IMPL.check(
                new ClassFileImporter().importClasses(AuditedServiceImpl.class));
    }
}
