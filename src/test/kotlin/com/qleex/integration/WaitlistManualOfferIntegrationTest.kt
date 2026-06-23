package com.qleex.integration

import com.qleex.waitlist.WaitlistService
import com.qleex.waitlist.dto.ManualOfferStatus
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.context.TestPropertySource
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * Manual /offer happy-path on real Hibernate (OSIV off; the base class cleans via TRUNCATE, not a
 * rollback, so there is NO surrounding tx — same shape as the HTTP controller path). A master triggers
 * "offer this idle gap now"; the match → rank → offer chain runs and the top eligible entry flips to
 * OFFERED.
 *
 * History: originally written as a regression for a SUSPECTED detached-entity LazyInitializationException
 * in WaitlistOfferService.issueOffer (it reads master.isActive / service.isActive /
 * client.telegramClientChatId on the entry the matcher returns). Empirical runs of the pre-fix derived
 * finder showed it does NOT throw here — the LazyInit I expected did not occur in this Hibernate setup —
 * so the repo fetch-join is an N+1 optimisation, not a crash fix, and this stands as the manual-offer
 * end-to-end test.
 */
@TestPropertySource(properties = ["app.waitlist.enabled=true"])
class WaitlistManualOfferIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var waitlistService: WaitlistService
    @Autowired lateinit var waitlistRepository: WaitlistEntryRepository

    // A future MONDAY (the default schedule day) so the slot engine yields free slots for the entry.
    private val monday: LocalDate = LocalDate.now().plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))

    @Test
    fun `manual offer issues an offer to the top eligible entry end-to-end (real PG, OSIV off)`() {
        val setup = setupMasterWithSchedule() // active, bookable MONDAY 9-18 master + 60-min service
        val master = masterProfileRepository.findById(setup.masterId).orElseThrow()
        val service = masterServiceRepository.findById(setup.serviceId).orElseThrow()

        val entry = waitlistRepository.save(
            WaitlistEntry(
                client = setup.clientUser,
                master = master,
                service = service,
                desiredDate = monday, // no desiredTimeFrom/To → matches any free slot in the day
                expiresAt = Instant.now().plus(7, ChronoUnit.DAYS),
                status = WaitlistEntryStatus.ACTIVE,
            ),
        )

        val result = waitlistService.triggerOfferForDate(setup.masterId, monday)

        assertEquals(ManualOfferStatus.OFFERED, result.status)
        // issueOffer flipped + persisted the status → confirms the whole chain ran (incl. the assoc reads).
        assertEquals(WaitlistEntryStatus.OFFERED, waitlistRepository.findById(entry.id!!).orElseThrow().status)
    }
}
