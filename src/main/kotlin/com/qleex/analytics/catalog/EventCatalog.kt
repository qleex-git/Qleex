package com.qleex.analytics.catalog

/**
 * Compile-time event catalog for analytics event validation.
 *
 * Version policy:
 * - Adding optional props: NO version bump
 * - Adding required props: version bump (new version coexists with old)
 * - Removing/renaming required props: version bump
 * - Backend treats unknown versions as valid (saved, logged as version_mismatch)
 *
 * Lifecycle:
 * - OBSERVATIONAL: cataloged, not yet verified against emitted payloads
 * - CERTIFIED: payload verified, safe for general analytics use (after Track 2.4 quality gate)
 * - CONSUMER_READY: downstream dashboards approved to depend on it
 */
object EventCatalog {

    data class EventDefinition(
        val name: String,
        val version: Int = 1,
        val requiredProps: Set<String> = emptySet(),
        val optionalProps: Set<String> = emptySet(),
        val category: EventCategory,
        val lifecycle: EventLifecycle = EventLifecycle.OBSERVATIONAL,
    )

    enum class EventCategory {
        AUTH, BOOKING, PAYMENT, SEARCH, REVIEW, FAVORITES, NAVIGATION, UI, ERROR, PERFORMANCE,
    }

    enum class EventLifecycle {
        OBSERVATIONAL, CERTIFIED, CONSUMER_READY,
    }

    /** Keyed by (name, version). */
    val ALL: Map<Pair<String, Int>, EventDefinition> by lazy { definitions.associateBy { it.name to it.version } }

    /** Lookup by name with explicit or default version. */
    fun find(name: String, version: Int = 1): EventDefinition? = ALL[name to version]

    /** All unique event names (any version). */
    val allNames: Set<String> by lazy { definitions.map { it.name }.toSet() }

    private val definitions: List<EventDefinition> = listOf(
        // === AUTH (7) ===
        EventDefinition("auth_mode_switch", requiredProps = setOf("mode"), category = EventCategory.AUTH),
        EventDefinition("otp_requested", requiredProps = setOf("mode"), category = EventCategory.AUTH),
        EventDefinition("auth_success", requiredProps = setOf("mode"), category = EventCategory.AUTH),
        EventDefinition("auth_failed", requiredProps = setOf("mode"), category = EventCategory.AUTH),
        EventDefinition("telegram_intent_requested", category = EventCategory.AUTH),
        EventDefinition("tma_auto_login_failed", category = EventCategory.AUTH),
        EventDefinition("slug_redirected", requiredProps = setOf("from", "to", "masterId"), category = EventCategory.AUTH),

        // === BOOKING FLOW (19) ===
        EventDefinition("booking_started", requiredProps = setOf("masterId"), category = EventCategory.BOOKING),
        EventDefinition("service_selected", requiredProps = setOf("serviceId", "masterId"), category = EventCategory.BOOKING),
        EventDefinition("variant_selected", requiredProps = setOf("variantId", "serviceId"), category = EventCategory.BOOKING),
        EventDefinition("date_selected", requiredProps = setOf("date", "masterId"), category = EventCategory.BOOKING),
        EventDefinition("slot_selected", requiredProps = setOf("startsAt", "masterId"), category = EventCategory.BOOKING),
        EventDefinition("booking_confirmed", requiredProps = setOf("masterId", "serviceId"), category = EventCategory.BOOKING),
        EventDefinition("booking_success", requiredProps = setOf("masterId", "serviceId"), category = EventCategory.BOOKING),
        EventDefinition("booking_abandoned", requiredProps = setOf("step"), category = EventCategory.BOOKING),
        EventDefinition("close_confirmation_shown", requiredProps = setOf("step"), category = EventCategory.BOOKING),
        EventDefinition("close_confirmation_stayed", requiredProps = setOf("step"), category = EventCategory.BOOKING),
        EventDefinition("rebook_service_prefilled", requiredProps = setOf("serviceId", "masterId"), category = EventCategory.BOOKING),
        EventDefinition("rebook_service_unavailable", requiredProps = setOf("serviceId", "masterId"), category = EventCategory.BOOKING),
        EventDefinition("booking_optimistic_applied", requiredProps = setOf("actionId", "action", "bookingId"), category = EventCategory.BOOKING),
        EventDefinition("booking_optimistic_rollback", requiredProps = setOf("actionId", "action", "bookingId"), category = EventCategory.BOOKING),
        EventDefinition("booking_action_success", requiredProps = setOf("action", "bookingId"), category = EventCategory.BOOKING),
        EventDefinition("gift_card_applied", requiredProps = setOf("balance"), category = EventCategory.BOOKING),
        EventDefinition("package_selected", requiredProps = setOf("packageId"), category = EventCategory.BOOKING),

        // === BOOKING ACTIONS (8) ===
        EventDefinition("reschedule_opened", requiredProps = setOf("bookingId"), category = EventCategory.BOOKING),
        EventDefinition("reschedule_date_selected", requiredProps = setOf("date"), category = EventCategory.BOOKING),
        EventDefinition("reschedule_suggestion_selected", requiredProps = setOf("startsAt", "bookingId"), category = EventCategory.BOOKING),
        EventDefinition("reschedule_slot_selected", requiredProps = setOf("startsAt"), category = EventCategory.BOOKING),
        EventDefinition("reschedule_confirmed", requiredProps = setOf("bookingId", "startsAt"), category = EventCategory.BOOKING),
        EventDefinition("reschedule_success", requiredProps = setOf("bookingId", "startsAt"), category = EventCategory.BOOKING),
        EventDefinition("reschedule_conflict", requiredProps = setOf("bookingId"), category = EventCategory.BOOKING),
        EventDefinition("booking_swipe_cancel_revealed", requiredProps = setOf("bookingId"), category = EventCategory.BOOKING),
        EventDefinition("booking_swipe_cancel_committed", requiredProps = setOf("bookingId"), category = EventCategory.BOOKING),

        // === CHAT (3) ===
        EventDefinition("chat_opened", requiredProps = setOf("bookingId"), category = EventCategory.BOOKING),
        EventDefinition("chat_opened_from_detail", requiredProps = setOf("bookingId"), category = EventCategory.BOOKING),
        EventDefinition("chat_message_sent", requiredProps = setOf("bookingId"), category = EventCategory.BOOKING),

        // === FAVORITES (7) ===
        EventDefinition("favorite_added", requiredProps = setOf("masterId"), category = EventCategory.FAVORITES),
        EventDefinition("favorite_removed", requiredProps = setOf("masterId"), category = EventCategory.FAVORITES),
        EventDefinition("favorite_undo_shown", requiredProps = setOf("masterId"), category = EventCategory.FAVORITES),
        EventDefinition("favorite_undo_accepted", requiredProps = setOf("masterId"), category = EventCategory.FAVORITES),
        EventDefinition("favorite_prompt_shown", requiredProps = setOf("context"), category = EventCategory.FAVORITES),
        EventDefinition("favorite_prompt_accepted", requiredProps = setOf("context"), category = EventCategory.FAVORITES),
        EventDefinition("favorite_prompt_dismissed", requiredProps = setOf("context"), category = EventCategory.FAVORITES),

        // === MASTER PROFILE (7) ===
        EventDefinition("master_profile_viewed", requiredProps = setOf("masterId"), category = EventCategory.NAVIGATION),
        EventDefinition("viewer_context_rebook_clicked", requiredProps = setOf("masterId"), category = EventCategory.NAVIGATION),
        EventDefinition("favorite_card_rebook_clicked", requiredProps = setOf("masterId"), category = EventCategory.NAVIGATION),
        EventDefinition("slug_copied", requiredProps = setOf("slug"), category = EventCategory.NAVIGATION),
        EventDefinition("slug_shared", requiredProps = setOf("slug"), category = EventCategory.NAVIGATION),
        EventDefinition("slug_change_success", requiredProps = setOf("oldSlug", "newSlug"), category = EventCategory.NAVIGATION),
        EventDefinition("slug_change_failed", requiredProps = setOf("slug"), category = EventCategory.NAVIGATION),

        // === FAVORITES PAGE (2) ===
        EventDefinition("favorites_page_viewed", category = EventCategory.FAVORITES),
        EventDefinition("favorites_sort_changed", requiredProps = setOf("sortBy"), category = EventCategory.FAVORITES),

        // === PORTFOLIO (2) ===
        EventDefinition("carousel_slide_changed", requiredProps = setOf("masterId", "slideIndex"), category = EventCategory.UI),
        EventDefinition("carousel_fullscreen_opened", requiredProps = setOf("masterId", "slideIndex"), category = EventCategory.UI),

        // === ONBOARDING (4) ===
        EventDefinition("onboarding_complete_shown", category = EventCategory.UI),
        EventDefinition("onboarding_complete_dismissed", category = EventCategory.UI),
        EventDefinition("onboarding_checklist_viewed", category = EventCategory.UI),
        EventDefinition("onboarding_step_clicked", requiredProps = setOf("step"), category = EventCategory.UI),

        // === PAGE/SHEET (3) ===
        EventDefinition("page_view", category = EventCategory.NAVIGATION),
        EventDefinition("sheet_opened", requiredProps = setOf("context"), category = EventCategory.UI),
        EventDefinition("sheet_closed", requiredProps = setOf("context"), category = EventCategory.UI),

        // === UI INTERACTIONS (7) ===
        EventDefinition("scroll_to_top_clicked", requiredProps = setOf("page"), category = EventCategory.UI),
        EventDefinition("empty_state_viewed", requiredProps = setOf("page"), category = EventCategory.UI),
        EventDefinition("empty_state_cta_clicked", requiredProps = setOf("page"), category = EventCategory.UI),
        EventDefinition("waitlist_joined", category = EventCategory.UI),
        EventDefinition("waitlist_removed", category = EventCategory.UI),
        EventDefinition("pull_refresh_triggered", requiredProps = setOf("page"), category = EventCategory.UI),
        EventDefinition("pull_refresh_failed", requiredProps = setOf("page"), category = EventCategory.UI),

        // === CONNECTION (3) ===
        EventDefinition("connection_lost", category = EventCategory.UI),
        EventDefinition("connection_restored", category = EventCategory.UI),
        EventDefinition("ios_focus_scroll", category = EventCategory.UI),

        // === ERROR (1) ===
        EventDefinition("error_boundary", category = EventCategory.ERROR),

        // === PERFORMANCE (3) ===
        EventDefinition("web_vital_lcp", requiredProps = setOf("value"), category = EventCategory.PERFORMANCE),
        EventDefinition("web_vital_inp", requiredProps = setOf("value"), category = EventCategory.PERFORMANCE),
        EventDefinition("web_vital_cls", requiredProps = setOf("value"), category = EventCategory.PERFORMANCE),

        // === API ERRORS (2) ===
        EventDefinition("api_error", requiredProps = setOf("status", "url"), category = EventCategory.ERROR),
        EventDefinition("network_error", requiredProps = setOf("url"), category = EventCategory.ERROR),

        // === FUTURE: PAYMENT (OBSERVATIONAL) ===
        EventDefinition("payment_started", requiredProps = setOf("bookingId", "amount", "paymentMode"), category = EventCategory.PAYMENT),
        EventDefinition("payment_method_selected", requiredProps = setOf("method", "bookingId"), category = EventCategory.PAYMENT),
        EventDefinition("payment_completed", requiredProps = setOf("bookingId", "amount"), category = EventCategory.PAYMENT),
        EventDefinition("payment_failed", requiredProps = setOf("bookingId", "errorType"), category = EventCategory.PAYMENT),

        // === FUTURE: SEARCH (OBSERVATIONAL) ===
        EventDefinition("search_performed", requiredProps = setOf("query", "resultCount"), category = EventCategory.SEARCH),
        EventDefinition("search_result_clicked", requiredProps = setOf("masterId", "position"), category = EventCategory.SEARCH),
        EventDefinition("search_no_results", requiredProps = setOf("query"), category = EventCategory.SEARCH),

        // === FUTURE: REVIEW (OBSERVATIONAL) ===
        EventDefinition("review_started", requiredProps = setOf("bookingId"), category = EventCategory.REVIEW),
        EventDefinition("review_submitted", requiredProps = setOf("bookingId", "rating"), category = EventCategory.REVIEW),

        // === FUTURE: NOTIFICATIONS (OBSERVATIONAL) ===
        EventDefinition("notification_opened", requiredProps = setOf("notificationId", "type"), category = EventCategory.NAVIGATION),

        // === FUTURE: PROFILE SHARE (OBSERVATIONAL) ===
        EventDefinition("profile_shared", requiredProps = setOf("masterId", "method"), category = EventCategory.NAVIGATION),
    )
}
