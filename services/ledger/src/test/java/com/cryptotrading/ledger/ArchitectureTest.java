package com.cryptotrading.ledger;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.cryptotrading.architecture.AbstractArchitectureTest;
import org.junit.jupiter.api.Test;

/** design.md 11.2 rules, and the separation of the portfolio read model (design.md 5.4.7, P7-T01). */
class ArchitectureTest extends AbstractArchitectureTest {

    private static final String PROJECTION = "com.cryptotrading.ledger.projection..";

    /**
     * The read model learns about balances only from ledger.events (and the rebuild's replay of ledger_entry): it uses
     * nothing of the write model, neither services nor mappers, entities or settings.
     */
    @Test
    void projectionDoesNotUseTheWriteModel() {
        noClasses()
                .that()
                .resideInAPackage(PROJECTION)
                .should()
                .dependOnClassesThat(
                        resideInAPackage("com.cryptotrading.ledger..").and(not(resideInAPackage(PROJECTION))))
                .check(importClasses());
    }

    /** And the write model does not know the read model. */
    @Test
    void writeModelDoesNotUseTheProjection() {
        noClasses()
                .that()
                .resideInAPackage("com.cryptotrading.ledger..")
                .and(not(resideInAPackage(PROJECTION)))
                .should()
                .dependOnClassesThat()
                .resideInAPackage(PROJECTION)
                .check(importClasses());
    }
}
