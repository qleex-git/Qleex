package com.qleex.notifications.campaigns

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * PR-§11.5 B1 — pin lifecycle predicates.
 *
 * isTerminal: COMPLETED / CANCELLED / FAILED — no further transition.
 * isMutableDraft: only DRAFT lets the API mutate title / subject / body
 * / audienceFilter. Everything else freezes the campaign content.
 */
class EmailCampaignStatusTest {

    @Test
    fun `terminal states are COMPLETED, CANCELLED, FAILED — and only those`() {
        for (status in EmailCampaignStatus.values()) {
            val expected = status in setOf(
                EmailCampaignStatus.COMPLETED,
                EmailCampaignStatus.CANCELLED,
                EmailCampaignStatus.FAILED,
            )
            assertTrue(status.isTerminal == expected, "$status isTerminal expected=$expected got=${status.isTerminal}")
        }
    }

    @Test
    fun `only DRAFT is mutable from the API`() {
        for (status in EmailCampaignStatus.values()) {
            if (status == EmailCampaignStatus.DRAFT) {
                assertTrue(status.isMutableDraft)
            } else {
                assertFalse(status.isMutableDraft, "$status must NOT be mutable")
            }
        }
    }
}
