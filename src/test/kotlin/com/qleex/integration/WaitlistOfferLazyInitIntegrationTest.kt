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
 * Regression for the offer path's LazyInitializationException. The match → rank → offer chain is
 * deliberately non-@Transactional (so a gist / optimistic-lock rollback inside issueOffer can't poison
 * the lock-guarded retry) and OSIV is off (application.yml), so by the time WaitlistOfferService.issueOffer
 * reads master.isActive / service.isActive / client.telegramClientChatId the WaitlistEntry is detached.
 * The matcher's finder previously returned uninitialised LAZY proxies (it only touches `service.id`, which
 * doesn't initialise the proxy), so issueOffer threw `LazyInitializationException: could not initialize
 * proxy - no Session` on the first real evaluation of any non-empty queue. The five existing waitlist tests
 * are all mock-based POJOs, so none caught it. The fix is a JOIN FETCH on
 * findAllByMasterIdAndDesiredDateAndStatusOrderByCreatedAtAsc; this test exercises the chain on real
 * Hibernate (no surrounding tx — the base class cleans via TRUNCATE, not rollback) and asserts the offer
 * goes out instead of crashing.
 */
@TestPropertySource(properties = ["app.waitlist.enabled=true"])
class WaitlistOfferLazyInitIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var waitlistService: WaitlistService
    @Autowired lateinit var waitlistRepository: WaitlistEntryRepository

    // A future MONDAY (the default schedule day) so the slot engine yields free slots for the entry.
    private val monday: LocalDate = LocalDate.now().plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY))

    @Test
    fun `manual offer reads master+service+client on the detached entry without LazyInit and offers the slot`() {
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

        // Pre-fix: this throws LazyInitializationException inside issueOffer (detached LAZY proxies).
        val result = waitlistService.triggerOfferForDate(setup.masterId, monday)

        assertEquals(ManualOfferStatus.OFFERED, result.status)
        // issueOffer flipped + persisted the status → confirms the whole chain ran past the lazy reads.
        assertEquals(WaitlistEntryStatus.OFFERED, waitlistRepository.findById(entry.id!!).orElseThrow().status)
    }
}
