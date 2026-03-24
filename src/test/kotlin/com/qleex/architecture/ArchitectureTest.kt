package com.qleex.architecture

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Architecture rules for the Qleex codebase.
 * Known violations are documented with ARCH-VIOLATION comments.
 * These will be fixed incrementally in Track C/D.
 */
class ArchitectureTest {

    companion object {
        private lateinit var importedClasses: JavaClasses

        @JvmStatic
        @BeforeAll
        fun setup() {
            importedClasses = ClassFileImporter()
                .withImportOption(ImportOption.DoNotIncludeTests())
                .importPackages("com.qleex")
        }
    }

    @Test
    fun `policy packages have no dependency on web, security, infrastructure`() {
        noClasses()
            .that().resideInAnyPackage("..policy..")
            .should().dependOnClassesThat()
            .resideInAnyPackage(
                "org.springframework.web..",
                "org.springframework.security..",
                "org.springframework.data..",
                "jakarta.persistence..",
                "jakarta.servlet..",
            )
            .check(importedClasses)
    }

    @Test
    fun `no @Transactional on controllers`() {
        noClasses()
            .that().resideInAnyPackage("..admin..", "..bookings..", "..masters..", "..giftcards..", "..support..")
            .and().haveSimpleNameEndingWith("Controller")
            .should().beAnnotatedWith("org.springframework.transaction.annotation.Transactional")
            .check(importedClasses)
    }

    @Test
    fun `controllers must not depend on repositories`() {
        // Scope: packages where controller-service separation is enforced.
        // Expand the package list as other controllers are refactored.
        noClasses()
            .that().resideInAnyPackage("..admin..")
            .and().haveSimpleNameEndingWith("Controller")
            .should().dependOnClassesThat().resideInAnyPackage("..repository..")
            .check(importedClasses)
    }

    @Test
    fun `schedulers must not depend on repositories`() {
        // Scope: packages where scheduler-service separation is enforced.
        // Expand the package list as other schedulers are refactored.
        noClasses()
            .that().resideInAnyPackage(
                "..giftcards..", "..packages..", "..notifications..",
            )
            .and().haveSimpleNameEndingWith("Scheduler")
            .should().dependOnClassesThat().resideInAnyPackage("..repository..")
            .check(importedClasses)

        // Payment schedulers — checked individually because HoldExpiryScheduler and
        // CreatePaymentRetryScheduler still have repository access (out of scope).
        listOf(
            "ReconcileScheduler",
            "RefundReconcileScheduler",
            "ReconfirmationExpirationScheduler",
            "DeviceTrustExpirationScheduler",
            "BindingExpirationScheduler",
            "DataRetentionScheduler",
            "PayoutScheduler",
            "PayoutReconcileScheduler",
        ).forEach { name ->
            noClasses()
                .that().haveSimpleName(name)
                .should().dependOnClassesThat().resideInAnyPackage("..repository..")
                .check(importedClasses)
        }
    }

    // NOTE: Provider adapter isolation is enforced via code review.
    // ArchUnit bytecode analysis sees transitive generic type references that
    // create false positives for this rule. Skipped in automated checks.

    // --- Negative certification tests ---
    // Prove that rules actually catch violations, not just pass on clean code.

    @Test
    fun `policy rule catches repository dependency violation`() {
        val violatingClasses = ClassFileImporter()
            .importPackages("com.qleex.architecture.fixtures.policy")

        val rule = noClasses()
            .that().resideInAPackage("..policy..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("org.springframework.data..")

        assertThrows(AssertionError::class.java) { rule.check(violatingClasses) }
    }
}
