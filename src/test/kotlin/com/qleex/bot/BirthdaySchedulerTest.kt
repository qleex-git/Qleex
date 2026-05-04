package com.qleex.bot

import com.qleex.clientnotes.ClientNoteRepository
import com.qleex.clientnotes.entity.ClientNote
import com.qleex.common.outbox.DomainEvent
import com.qleex.common.outbox.OutboxService
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.retention.enums.SuppressionCategory
import com.qleex.retention.repository.NotificationCategoryOptOutRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import java.time.*
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class BirthdaySchedulerTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    @Mock lateinit var clientNoteRepository: ClientNoteRepository

    @Mock lateinit var outboxService: OutboxService

    @Mock lateinit var executor: ScheduledJobExecutor

    @Mock lateinit var suppressionRepository: NotificationCategoryOptOutRepository

    private lateinit var scheduler: BirthdayScheduler

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterProfileId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val clientNoteId = UUID.fromString("00000000-0000-0000-0000-000000000030")

    private fun masterProfile(timezone: String = "UTC"): MasterProfile {
        val masterUser = testUser(id = masterUserId, role = Role.MASTER, telegramMasterChatId = 100L)
        val master = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow", timezone = timezone)
        setId(master, masterProfileId)
        return master
    }

    private fun clientNote(master: MasterProfile, birthday: LocalDate, lastGreetingYear: Int? = null): ClientNote {
        val clientUser = testUser(id = clientUserId, role = Role.CLIENT, name = "Client", telegramClientChatId = 200L)
        val cn = ClientNote(master = master, client = clientUser, note = "Test", birthday = birthday, lastBirthdayGreetingYear = lastGreetingYear)
        setId(cn, clientNoteId)
        return cn
    }

    @BeforeEach
    fun setUp() {
        whenever(suppressionRepository.existsByUserIdAndCategory(any(), any())).thenReturn(false)
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
    }

    private fun buildScheduler(clock: Clock): BirthdayScheduler {
        // F49 follow-up: BirthdayScheduler now wraps each per-master pass in
        // its own programmatic transaction (TransactionTemplate). The mock
        // PlatformTransactionManager + getTransaction() stub keeps unit
        // tests outside an integration container.
        val txManager = mock<org.springframework.transaction.PlatformTransactionManager>()
        whenever(txManager.getTransaction(any())).thenReturn(mock())
        scheduler = BirthdayScheduler(
            masterProfileRepository, clientNoteRepository, outboxService,
            executor, suppressionRepository, clock, txManager,
        )
        return scheduler
    }

    @Test
    fun `sendsBirthdayGreeting`() {
        // Clock at 09:15 UTC on June 15
        val clock = Clock.fixed(
            LocalDate.of(2026, 6, 15).atTime(9, 15).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        val cn = clientNote(master, LocalDate.of(1990, 6, 15))
        whenever(clientNoteRepository.findEligibleForGreeting(masterProfileId, 2026)).thenReturn(listOf(cn))

        scheduler.sendBirthdayGreetings()

        val captor = argumentCaptor<DomainEvent>()
        verify(outboxService).publish(captor.capture())
        val event = captor.firstValue as DomainEvent.BirthdayGreeting
        assertEquals("Master", event.data.masterName)
        assertEquals("Client", event.data.clientName)
        assertEquals(2026, cn.lastBirthdayGreetingYear)
    }

    @Test
    fun `skipsAlreadyGreetedThisYear`() {
        val clock = Clock.fixed(
            LocalDate.of(2026, 6, 15).atTime(9, 15).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))
        // Repository returns empty because lastBirthdayGreetingYear == 2026
        whenever(clientNoteRepository.findEligibleForGreeting(masterProfileId, 2026)).thenReturn(emptyList())

        scheduler.sendBirthdayGreetings()

        verify(outboxService, never()).publish(any<DomainEvent>())
    }

    @Test
    fun `feb29MatchesMar1InNonLeapYear`() {
        // March 1, 2025 (non-leap) at 09:10 UTC
        val clock = Clock.fixed(
            LocalDate.of(2025, 3, 1).atTime(9, 10).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        val cn = clientNote(master, LocalDate.of(2000, 2, 29))
        whenever(clientNoteRepository.findEligibleForGreeting(masterProfileId, 2025)).thenReturn(listOf(cn))

        scheduler.sendBirthdayGreetings()

        verify(outboxService).publish(any<DomainEvent>())
        assertEquals(2025, cn.lastBirthdayGreetingYear)
    }

    @Test
    fun `skipsOutsideSendWindow`() {
        // Clock at 10:00 UTC — outside 09:00-09:29 window
        val clock = Clock.fixed(
            LocalDate.of(2026, 6, 15).atTime(10, 0).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        scheduler.sendBirthdayGreetings()

        verify(outboxService, never()).publish(any<DomainEvent>())
        verify(clientNoteRepository, never()).findEligibleForGreeting(any(), any())
    }

    @Test
    fun `respectsSuppression`() {
        val clock = Clock.fixed(
            LocalDate.of(2026, 6, 15).atTime(9, 15).toInstant(ZoneOffset.UTC),
            ZoneOffset.UTC,
        )
        buildScheduler(clock)

        val master = masterProfile("UTC")
        whenever(masterProfileRepository.findAllByIsActiveTrue(any())).thenReturn(PageImpl(listOf(master)))

        val cn = clientNote(master, LocalDate.of(1990, 6, 15))
        whenever(clientNoteRepository.findEligibleForGreeting(masterProfileId, 2026)).thenReturn(listOf(cn))
        whenever(suppressionRepository.existsByUserIdAndCategory(clientUserId, SuppressionCategory.BIRTHDAY_MESSAGES)).thenReturn(true)

        scheduler.sendBirthdayGreetings()

        verify(outboxService, never()).publish(any<DomainEvent>())
        assertEquals(2026, cn.lastBirthdayGreetingYear) // year updated even with suppression
    }
}
