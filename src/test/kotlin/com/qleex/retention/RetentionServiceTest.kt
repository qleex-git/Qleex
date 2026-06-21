package com.qleex.retention

import com.qleex.analytics.query.RetentionRevenueQueries
import com.qleex.audit.AuditService
import com.qleex.fixtures.TestIdHelper
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.retention.dto.EligibilityEvaluation
import com.qleex.retention.dto.RebookCandidateProjection
import com.qleex.retention.dto.RebookRecommendation
import com.qleex.retention.enums.EligibilityResult
import com.qleex.retention.repository.RebookManualCandidateRepository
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
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RetentionServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var candidateRepository: RebookManualCandidateRepository
    @Mock lateinit var eligibilityService: RebookEligibilityService
    @Mock lateinit var recommendationService: RebookRecommendationService
    @Mock lateinit var dispatchService: RebookDispatchService
    @Mock lateinit var revenueQueries: RetentionRevenueQueries
    @Mock lateinit var auditService: AuditService

    private val clock = Clock.fixed(Instant.parse("2026-06-01T12:00:00Z"), ZoneOffset.UTC)
    private val props = RebookProperties()
    private lateinit var service: RetentionService

    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000002")

    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun master(): MasterProfile =
        MasterProfile(user = masterUser, displayName = "M", city = "Moscow", timezone = "UTC").also { TestIdHelper.setId(it, masterId) }

    private fun candidate(): RebookCandidateProjection = mock {
        on { getClientId() } doReturn clientId
        on { getMasterProfileId() } doReturn masterId
    }

    private val recommendation = RebookRecommendation(serviceId = null, serviceName = null, nextSlotAt = null, deepLinkUrl = "https://x")

    @BeforeEach
    fun setUp() {
        service = RetentionService(
            masterProfileRepository, userRepository, candidateRepository, eligibilityService,
            recommendationService, dispatchService, revenueQueries, props, auditService, SimpleMeterRegistry(), clock,
        )
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(master())
    }

    @Test
    fun `summary converts kopecks to rubles and reports counts`() {
        whenever(revenueQueries.recoveredKopecksForMaster(eq(masterId), any())).thenReturn(500_000L)
        whenever(revenueQueries.recoveredCountForMaster(eq(masterId), any())).thenReturn(3L)
        whenever(revenueQueries.sentCountForMaster(eq(masterId), any())).thenReturn(10L)
        whenever(candidateRepository.countCandidatesForMaster(eq(masterId), any(), any())).thenReturn(4L)

        val dto = service.summary(masterUser, 30)

        assertEquals(30, dto.periodDays)
        assertEquals(5000L, dto.recoveredRubles) // 500_000 kopecks ÷ 100
        assertEquals(3L, dto.recoveredCount)
        assertEquals(10L, dto.sentCount)
        assertEquals(4L, dto.atRiskCount)
    }

    @Test
    fun `remindAll dispatches eligible candidates and reuses the engine`() {
        val c = candidate()
        whenever(candidateRepository.findCandidatesForMaster(eq(masterId), any(), any(), eq(props.maxManualBatch))).thenReturn(listOf(c))
        whenever(eligibilityService.evaluate(eq(c), any())).thenReturn(EligibilityEvaluation(EligibilityResult.ELIGIBLE, overdueDays = 20))
        whenever(recommendationService.recommend(c)).thenReturn(recommendation)
        whenever(userRepository.findById(clientId)).thenReturn(Optional.of(testUser(id = clientId)))
        whenever(masterProfileRepository.findById(masterId)).thenReturn(Optional.of(master()))

        val result = service.remindAll(masterUser)

        assertEquals(1, result.sent)
        assertEquals(0, result.skipped)
        verify(dispatchService).dispatch(any(), any(), any(), eq(recommendation), eq(c))
        verify(auditService).log(eq("RETENTION_MANUAL_REMIND"), eq(masterUserId), eq("MASTER_PROFILE"), any(), any(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `remindAll skips an ineligible candidate without dispatching, recording the reason`() {
        val c = candidate()
        whenever(candidateRepository.findCandidatesForMaster(eq(masterId), any(), any(), any())).thenReturn(listOf(c))
        whenever(eligibilityService.evaluate(eq(c), any())).thenReturn(EligibilityEvaluation(EligibilityResult.NOT_OVERDUE))

        val result = service.remindAll(masterUser)

        assertEquals(0, result.sent)
        assertEquals(1, result.skipped)
        assertEquals(1, result.skipReasons["NOT_OVERDUE"])
        verify(dispatchService, never()).dispatch(any(), any(), any(), any(), any())
    }
}
