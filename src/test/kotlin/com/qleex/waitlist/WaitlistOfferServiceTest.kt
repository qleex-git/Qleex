package com.qleex.waitlist

import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.waitlist.entity.WaitlistEntry
import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.repository.WaitlistEntryRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.orm.ObjectOptimisticLockingFailureException
import java.time.*
import java.util.*

@ExtendWith(MockitoExtension::class)
class WaitlistOfferServiceTest {

    @Mock lateinit var repository: WaitlistEntryRepository

    @Mock lateinit var outboxService: OutboxService

    private val meterRegistry = SimpleMeterRegistry()
    private val clock = Clock.fixed(Instant.parse("2026-03-22T10:00:00Z"), ZoneId.of("UTC"))
    private val properties = WaitlistProperties()

    private lateinit var offerService: WaitlistOfferService

    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val clientUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testEntry(): WaitlistEntry {
        val masterUser = testUser(id = masterUserId, role = Role.MASTER)
        val clientUser = testUser(id = clientUserId, role = Role.CLIENT, telegramClientChatId = 12345L)
        val profile = MasterProfile(user = masterUser, displayName = "Мастер", city = "Moscow")
        profile.timezone = "Europe/Moscow"
        setId(profile, masterId)
        val svc = MasterService(master = profile, name = "Маникюр", priceKopecks = 200000, durationMinutes = 60)
        setId(svc, serviceId)
        val entry = WaitlistEntry(
            client = clientUser, master = profile, service = svc,
            desiredDate = LocalDate.of(2026, 3, 25),
            expiresAt = Instant.parse("2026-03-26T00:00:00Z"),
        )
        setId(entry, UUID.randomUUID())
        return entry
    }

    @BeforeEach
    fun setUp() {
        offerService = WaitlistOfferService(repository, outboxService, properties, meterRegistry, clock)
    }

    @Test
    fun `issueOffer sets OFFERED, timestamps, and publishes event`() {
        val entry = testEntry()
        whenever(repository.save(any<WaitlistEntry>())).thenAnswer { it.arguments[0] }

        offerService.issueOffer(entry)

        assertEquals(WaitlistEntryStatus.OFFERED, entry.status)
        assertNotNull(entry.offeredAt)
        assertNotNull(entry.offerExpiresAt)
        assertEquals(
            Instant.parse("2026-03-22T10:00:00Z").plusSeconds(60 * 60),
            entry.offerExpiresAt,
        )
        verify(outboxService).publish(any<DomainEvent.WaitlistSlotAvailable>())
        verify(repository).save(entry)
    }

    @Test
    fun `issueOffer does not re-offer already OFFERED entry`() {
        val entry = testEntry()
        entry.status = WaitlistEntryStatus.OFFERED

        offerService.issueOffer(entry)

        verify(repository, never()).save(any())
        verify(outboxService, never()).publish(any())
    }

    // --- B2.5: isActive validation ---

    @Test
    fun `issueOffer skips when master inactive`() {
        val entry = testEntry()
        entry.master.isActive = false

        offerService.issueOffer(entry)

        assertEquals(WaitlistEntryStatus.ACTIVE, entry.status)
        verify(repository, never()).save(any())
        verify(outboxService, never()).publish(any())
    }

    @Test
    fun `issueOffer skips when service inactive`() {
        val entry = testEntry()
        entry.service.isActive = false

        offerService.issueOffer(entry)

        assertEquals(WaitlistEntryStatus.ACTIVE, entry.status)
        verify(repository, never()).save(any())
        verify(outboxService, never()).publish(any())
    }

    // --- B2.5: Optimistic lock ---

    @Test
    fun `issueOffer catches OptimisticLockingFailureException and skips`() {
        val entry = testEntry()
        whenever(repository.save(any<WaitlistEntry>()))
            .thenThrow(ObjectOptimisticLockingFailureException(WaitlistEntry::class.java, "concurrent"))

        offerService.issueOffer(entry)

        // Entry status was set to OFFERED before save, but save failed — caller should not propagate
        verify(outboxService, never()).publish(any())
        assertEquals(1.0, meterRegistry.counter("waitlist.offer_conflict").count())
    }
}
