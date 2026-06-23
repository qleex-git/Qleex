package com.qleex.reviews

import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * Single source of truth for the `app.review.moderation.enabled` runtime gate. When ON,
 * [ReviewService.createReview] stamps new reviews `PENDING_REVIEW` (hidden + not rating-counted until
 * an admin approves). When OFF, reviews are created APPROVED (legacy auto-publish). Mirrors
 * [com.qleex.masters.MasterModerationFeatureFlag]; prints its state on boot so operators can confirm
 * the flag from container logs without hitting /actuator/info.
 */
@Component
class ReviewModerationFeatureFlag(private val props: ReviewModerationProperties) {
    private val log = LoggerFactory.getLogger(ReviewModerationFeatureFlag::class.java)

    val isEnabled: Boolean get() = props.enabled

    @PostConstruct
    fun logState() {
        if (props.enabled) {
            log.info("Review pre-publish moderation is ON — new reviews start PENDING_REVIEW until approved.")
        } else {
            log.info("Review pre-publish moderation is OFF — new reviews auto-publish (APPROVED).")
        }
    }
}
