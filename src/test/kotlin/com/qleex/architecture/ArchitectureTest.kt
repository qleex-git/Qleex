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

    // =====================================================================
    // Rule: DomainEventHandlers handling suppressible events MUST inject
    // NotificationDispatchService (Phase A1, full audit 2026-05-27).
    //
    // Stage 5's "single chokepoint" invariant — every handler that fires
    // user-visible suppressible notifications MUST route through dispatch
    // for channel-off / category-opt-out / quiet-hours enforcement. The
    // historic gap: 4 handlers silently bypassed dispatch (CRITICAL —
    // users with quiet-hours still got pinged). Wired in commit eccb8fca;
    // this rule guards against future drift.
    //
    // Enforcement: any class implementing DomainEventHandler whose
    // simple name ends with "NotificationHandler" must depend on
    // com.qleex.notifications.dispatch.NotificationDispatchService.
    //
    // **Exemption list**: handlers whose supportedTypes() are ALL T1 floor
    // (transactional, never suppressible) — listed by name. GiftCardHandler
    // is exempt because GIFT_CARD_ACTIVATED is T1 (recipient may be
    // anonymous — can't read prefs). BookingNotificationHandler under
    // common.outbox is the Telegram leg counterpart already wired.
    // =====================================================================

    @Test
    fun `notification handlers must depend on NotificationDispatchService`() {
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
            .that().implement("com.qleex.common.outbox.DomainEventHandler")
            .and().haveSimpleNameEndingWith("NotificationHandler")
            // Exemptions: T1-only handlers (no suppressible types).
            .and().doNotHaveSimpleName("GiftCardNotificationHandler")
            .should().dependOnClassesThat()
            .haveFullyQualifiedName("com.qleex.notifications.dispatch.NotificationDispatchService")
            .check(importedClasses)
    }

    // =====================================================================
    // Rule N+1: Lifecycle / security email handlers MUST funnel through
    // EmailSendPipeline (the C2.1 extraction).
    //
    // **Why this rule**: 7 per-domain handlers (SecurityAlert, Support,
    // EmailManagement, Payout, CampaignReview, Export, AdminWorkflow)
    // were extracted from LifecycleEmailService in Phase C2. Each MUST
    // dispatch through EmailSendPipeline.send() — that's where the 8
    // compliance headers (List-Unsubscribe, Auto-Submitted, etc.) land
    // on the OutgoingEmail, the TRANSACTIONAL_UNTRACKED config-set is
    // hardcoded (Invariant 1: never emit Open/Click for security mail),
    // and the email.render.error counter fires. A future handler that
    // calls EmailDeliveryService directly would re-implement these in
    // an ad-hoc way and silently drop one of the invariants.
    //
    // Enforcement: any @Component class in notifications.transport whose
    // simple name ends with "EmailHandler" must depend on
    // com.qleex.notifications.transport.EmailSendPipeline.
    // =====================================================================

    @Test
    fun `lifecycle email handlers must depend on EmailSendPipeline`() {
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
            .that().resideInAPackage("com.qleex.notifications.transport")
            .and().haveSimpleNameEndingWith("EmailHandler")
            .should().dependOnClassesThat()
            .haveFullyQualifiedName("com.qleex.notifications.transport.EmailSendPipeline")
            .check(importedClasses)
    }

    // =====================================================================
    // Rule N+2: Booking-domain content builders MUST funnel through
    // NotificationRenderPipeline (the C3.1 extraction).
    //
    // **Why this rule**: 7 per-domain builders were extracted from
    // NotificationContentBuilder in Phase C3.2–C3.8 (Engagement /
    // Reschedule / AbandonedBooking / BookingReassigned / DailySummary /
    // BookingSms / BookingEmail). Each MUST call NotificationRenderPipeline
    // to construct the canonical model (legal footer + paymentsEnabled
    // flag + extras merge) and dispatch the render. A builder that calls
    // EmailTemplateRenderer directly would re-implement the model shape
    // and silently miss the paymentsEnabled flag — breaking the Offline
    // Settlement Mode branching that booking templates rely on (#ca920bb).
    //
    // Enforcement: any @Component in com.qleex.notifications.content
    // whose simple name ends with "ContentBuilder" must depend on
    // NotificationRenderPipeline.
    //
    // Exemption: NotificationContentBuilder itself is the orchestrator
    // that synthesises the pipeline as its lazy fallback — it depends on
    // EmailTemplateRenderer directly to pass through to the pipeline ctor.
    // BookingSmsContentBuilder is exempt (SMS path uses only the
    // formatDateTime helper — no template render, no model shape concern).
    // =====================================================================

    @Test
    fun `booking content builders must depend on NotificationRenderPipeline`() {
        com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes()
            .that().resideInAPackage("com.qleex.notifications.content")
            .and().haveSimpleNameEndingWith("ContentBuilder")
            // Orchestrator + SMS-only path exempt — see KDoc above.
            .and().doNotHaveSimpleName("NotificationContentBuilder")
            .and().doNotHaveSimpleName("BookingSmsContentBuilder")
            .should().dependOnClassesThat()
            .haveFullyQualifiedName("com.qleex.notifications.content.NotificationRenderPipeline")
            .check(importedClasses)
    }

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
