package com.qleex.retention

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.retention.dto.EligibilityEvaluation
import com.qleex.retention.dto.RebookCandidateProjection
import com.qleex.retention.dto.RebookRecommendation
import com.qleex.retention.enums.EligibilityResult
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.*

@ExtendWith(MockitoExtension::class)
@org.mockito.junit.jupiter.MockitoSettings(strictness = org.mockito.quality.Strictness.LENIENT)
class RebookReminderSchedulerTest {

    @Mock lateinit var candidateService: RebookCandidateService

    @Mock lateinit var eligibilityService: RebookEligibilityService

    @Mock lateinit var recommendationService: RebookRecommendationService

    @Mock lateinit var dispatchService: RebookDispatchService

    @Mock lateinit var executor: ScheduledJobExecutor

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var masterProfileRepository: MasterProfileRepository

    private val meterRegistry = SimpleMeterRegistry()
    private lateinit var scheduler: RebookReminderScheduler

    private fun candidate(clientId: UUID = UUID.randomUUID(), masterId: UUID = UUID.randomUUID()): RebookCandidateProjection {
        val mpId = UUID.randomUUID()
        return object : RebookCandidateProjection {
            override fun getClientId() = clientId
            override fun getClientName() = "Client"
            override fun getClientChatId() = 123L
            override fun getMasterId() = masterId
            override fun getMasterProfileId() = mpId
            override fun getMasterDisplayName() = "Master"
            override fun getMasterSlug() = "slug"
            override fun getMasterTimezone() = "Europe/Moscow"
            override fun getLastServiceId() = UUID.randomUUID()
            override fun getLastServiceName() = "Haircut"
            override fun getLastServiceActive() = true
            override fun getLastVisitAt() = Instant.now().minus(30, ChronoUnit.DAYS)
        }
    }

    @BeforeEach
    fun setUp() {
        val properties = RebookProperties(maxPerRun = 5)
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = RebookReminderScheduler(
            candidateService, eligibilityService, recommendationService, dispatchService,
            executor, userRepository, masterProfileRepository, properties, meterRegistry,
        )
    }

    @Test
    fun `processes multiple pages`() {
        val c1 = candidate()
        val c2 = candidate()
        val c3 = candidate()
        // Sequential stubs: first call → page1, second → page2, third → empty (done)
        whenever(candidateService.fetchPage(anyOrNull(), anyOrNull()))
            .thenReturn(listOf(c1, c2))
            .thenReturn(listOf(c3))
            .thenReturn(emptyList())

        whenever(eligibilityService.evaluate(any(), any())).thenReturn(
            EligibilityEvaluation(EligibilityResult.ELIGIBLE, 10, LocalDate.now())
        )
        whenever(recommendationService.recommend(any())).thenReturn(
            RebookRecommendation(null, null, null, "https://example.com")
        )
        val masterUser = testUser(role = Role.MASTER)
        val master = MasterProfile(user = masterUser, displayName = "M", city = "Moscow")
        master.javaClass.getDeclaredField("id").apply { isAccessible = true; set(master, UUID.randomUUID()) }

        whenever(userRepository.findById(any())).thenReturn(Optional.of(testUser()))
        whenever(masterProfileRepository.findById(any())).thenReturn(Optional.of(master))

        scheduler.run()

        verify(dispatchService, times(3)).dispatch(any(), any(), any(), any(), any())
    }

    @Test
    fun `stops at max per run`() {
        // 10 candidates but max is 5; all fit in one page
        val candidates = (1..10).map { candidate() }
        whenever(candidateService.fetchPage(anyOrNull(), anyOrNull())).thenReturn(candidates)

        whenever(eligibilityService.evaluate(any(), any())).thenReturn(
            EligibilityEvaluation(EligibilityResult.ELIGIBLE, 10, LocalDate.now())
        )
        whenever(recommendationService.recommend(any())).thenReturn(
            RebookRecommendation(null, null, null, "https://example.com")
        )
        val masterUser = testUser(role = Role.MASTER)
        val master = MasterProfile(user = masterUser, displayName = "M", city = "Moscow")
        master.javaClass.getDeclaredField("id").apply { isAccessible = true; set(master, UUID.randomUUID()) }

        whenever(userRepository.findById(any())).thenReturn(Optional.of(testUser()))
        whenever(masterProfileRepository.findById(any())).thenReturn(Optional.of(master))

        scheduler.run()

        verify(dispatchService, times(5)).dispatch(any(), any(), any(), any(), any())
    }

    @Test
    fun `executes via executor`() {
        whenever(candidateService.fetchPage(anyOrNull(), anyOrNull())).thenReturn(emptyList())

        scheduler.run()

        verify(executor).execute<Unit>(argThat<JobConfig> { name == "rebook-reminders" }, any())
    }

    @Test
    fun `skips when disabled`() {
        val disabledProps = RebookProperties(enabled = false)
        val disabledScheduler = RebookReminderScheduler(
            candidateService, eligibilityService, recommendationService, dispatchService,
            executor, userRepository, masterProfileRepository, disabledProps, meterRegistry,
        )

        disabledScheduler.run()

        verify(executor, never()).execute<Unit>(any(), any())
        verify(candidateService, never()).fetchPage(anyOrNull(), anyOrNull())
    }

    @Test
    fun `tracks metrics`() {
        val c1 = candidate()
        val c2 = candidate()
        whenever(candidateService.fetchPage(anyOrNull(), anyOrNull()))
            .thenReturn(listOf(c1, c2))
            .thenReturn(emptyList())

        whenever(eligibilityService.evaluate(eq(c1), any())).thenReturn(
            EligibilityEvaluation(EligibilityResult.ELIGIBLE, 10, LocalDate.now())
        )
        whenever(eligibilityService.evaluate(eq(c2), any())).thenReturn(
            EligibilityEvaluation(EligibilityResult.NOT_OVERDUE)
        )
        whenever(recommendationService.recommend(any())).thenReturn(
            RebookRecommendation(null, null, null, "https://example.com")
        )
        val masterUser = testUser(role = Role.MASTER)
        val master = MasterProfile(user = masterUser, displayName = "M", city = "Moscow")
        master.javaClass.getDeclaredField("id").apply { isAccessible = true; set(master, UUID.randomUUID()) }

        whenever(userRepository.findById(any())).thenReturn(Optional.of(testUser()))
        whenever(masterProfileRepository.findById(any())).thenReturn(Optional.of(master))

        scheduler.run()

        assertEquals(1.0, meterRegistry.counter("retention.run_total").count())
        assertEquals(1.0, meterRegistry.counter("retention.skipped", "reason", "NOT_OVERDUE").count())
    }
}
