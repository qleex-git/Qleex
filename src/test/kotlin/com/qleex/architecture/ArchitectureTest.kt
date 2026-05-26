package com.qleex.architecture

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

/**
 * Architecture rules for the Qleex codebase.
 *
 * Rules use two enforcement strategies:
 * - **Global**: applies to all classes matching a naming convention (e.g. *Controller).
 *   Known legacy violations are excluded by name and tracked for incremental cleanup.
 * - **Allowlist**: only explicitly listed clean classes are checked (used when
 *   the majority of a class category still violates).
 *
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

        // --- Known violations: controllers that still access repositories directly ---
        // ARCH-VIOLATION: Track C/D will extract these into services.
        private val controllersWithRepoAccess = setOf(
            "TestDataController",        // test-only, seeds data directly
            "WhoamiController",          // reads identities, saves user profile
            "SupportController",         // support dashboard queries
            "AdminPromoCodeController",  // admin CRUD on promo codes
            "WebhookController",         // payment webhook idempotency check
            "BookingController",         // tip lookup via repo
            "PaymentOpsController",      // admin payment ops
        )

        // --- Known violations: schedulers that still access repositories directly ---
        // ARCH-VIOLATION: most schedulers pre-date the ScheduledJobExecutor service pattern.
        // Clean schedulers are checked individually via allowlist.
        private val cleanSchedulers = listOf(
            // payment schedulers (service-delegated)
            "ReconcileScheduler",
            "RefundReconcileScheduler",
            "ReconfirmationExpirationScheduler",
            "DeviceTrustExpirationScheduler",
            "BindingExpirationScheduler",
            "RetentionScheduler",
            "PayoutScheduler",
            "PayoutReconcileScheduler",
            // notifications (service-delegated)
            "AlertEvaluationScheduler",
            "PushEndpointExpiryScheduler",
            "InboxNotificationExpiryScheduler",
            // gift cards & packages (service-delegated)
            "GiftCardExpiryScheduler",
            "PackageExpiryScheduler",
        )
    }

    // =====================================================================
    // Rule 1: Policy classes must remain pure domain logic
    // =====================================================================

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
    fun `policy classes must not depend on repositories or outbox`() {
        noClasses()
            .that().resideInAnyPackage("..policy..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("..repository..", "..outbox..")
            .check(importedClasses)
    }

    // =====================================================================
    // Rule 2: Controllers must not depend on repositories (global, with exclusions)
    // =====================================================================

    @Test
    fun `controllers must not depend on repositories`() {
        noClasses()
            .that().haveSimpleNameEndingWith("Controller")
            .and().haveSimpleNameNotStartingWith("TestData")    // test-only
            // exclude known legacy violations tracked for Track C/D
            .and().doNotHaveSimpleName("WhoamiController")
            .and().doNotHaveSimpleName("SupportController")
            .and().doNotHaveSimpleName("AdminPromoCodeController")
            .and().doNotHaveSimpleName("WebhookController")
            .and().doNotHaveSimpleName("BookingController")
            .and().doNotHaveSimpleName("PaymentOpsController")
            // Both look up UserAuthIdentityRepository.findAllByUserId to resolve
            // the actor's email for the audit-export confirmation email
            // (commit ddd4079). Will be extracted into AdminActorEmailResolver
            // service when Track C/D revisits admin-side refactors. Tracked
            // under arch-debt; mirrors the WhoamiController/SupportController
            // exemption pattern.
            .and().doNotHaveSimpleName("AdminController")
            .and().doNotHaveSimpleName("AdminSalonExportController")
            // Stage 4 (2026-05-26) — both look up UserAuthIdentityRepository
            // .findAllByUserId: ReauthController to verify the actor has at
            // least one EMAIL/PHONE identity for OTP step-up, and
            // IdentityManagementController to build the alert-channel list
            // when an identity is connected/disconnected. Mirrors the
            // AdminController exemption pattern; will move to a
            // UserIdentityResolver service when Track C/D revisits.
            .and().doNotHaveSimpleName("ReauthController")
            .and().doNotHaveSimpleName("IdentityManagementController")
            .should().dependOnClassesThat().resideInAnyPackage("..repository..")
            .check(importedClasses)
    }

    // =====================================================================
    // Rule 3: No @Transactional on controllers (global)
    // =====================================================================

    @Test
    fun `no class-level @Transactional on controllers`() {
        noClasses()
            .that().haveSimpleNameEndingWith("Controller")
            .should().beAnnotatedWith("org.springframework.transaction.annotation.Transactional")
            .check(importedClasses)
    }

    @Test
    fun `no method-level @Transactional on controllers`() {
        // ARCH-VIOLATION: AdminPromoCodeController has @Transactional on create/updateStatus.
        // Will be fixed when CRUD is extracted to a service in Track C/D.
        noMethods()
            .that().areDeclaredInClassesThat().haveSimpleNameEndingWith("Controller")
            .and().areDeclaredInClassesThat().doNotHaveSimpleName("AdminPromoCodeController")
            .should().beAnnotatedWith("org.springframework.transaction.annotation.Transactional")
            .check(importedClasses)
    }

    // =====================================================================
    // Rule 4: Clean schedulers must not depend on repositories (allowlist)
    // =====================================================================

    @Test
    fun `schedulers must not depend on repositories`() {
        // Allowlist approach: only schedulers known to be clean are checked.
        // As legacy schedulers are refactored, add them to cleanSchedulers.
        cleanSchedulers.forEach { name ->
            noClasses()
                .that().haveSimpleName(name)
                .should().dependOnClassesThat().resideInAnyPackage("..repository..")
                .check(importedClasses)
        }
    }

    // =====================================================================
    // Rule 5: Query services must not depend on outbox
    // =====================================================================

    @Test
    fun `query services must not depend on outbox`() {
        noClasses()
            .that().haveSimpleNameContaining("QueryService")
            .should().dependOnClassesThat().resideInAnyPackage("..outbox..")
            .check(importedClasses)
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
