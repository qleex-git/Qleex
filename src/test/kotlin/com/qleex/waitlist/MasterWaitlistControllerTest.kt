package com.qleex.waitlist

import com.qleex.TestSecurityArgumentResolver
import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.mockUser
import com.qleex.security.JwtAuthFilter
import com.qleex.security.JwtService
import com.qleex.security.RateLimitFilter
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.waitlist.dto.ManualOfferResultDto
import com.qleex.waitlist.dto.ManualOfferStatus
import com.qleex.waitlist.dto.MasterWaitlistEntryDto
import com.qleex.waitlist.enums.WaitlistEntryStatus
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest
import org.springframework.context.annotation.Import
import org.springframework.test.context.bean.override.mockito.MockitoBean
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@WebMvcTest(MasterWaitlistController::class)
@AutoConfigureMockMvc(addFilters = false)
@Import(TestSecurityArgumentResolver::class)
class MasterWaitlistControllerTest {

    @Autowired lateinit var mockMvc: MockMvc

    @MockitoBean lateinit var waitlistService: WaitlistService

    @MockitoBean lateinit var masterProfileService: MasterProfileService

    @MockitoBean lateinit var jwtService: JwtService

    @MockitoBean lateinit var jwtAuthFilter: JwtAuthFilter

    @MockitoBean lateinit var rateLimitFilter: RateLimitFilter

    @MockitoBean lateinit var staffIpAllowlistFilter: com.qleex.security.StaffIpAllowlistFilter

    private val masterProfileId = UUID.fromString("00000000-0000-0000-0000-000000000010")

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = testUser(role = Role.MASTER), displayName = "Мастер", city = "Moscow")
        val field = MasterProfile::class.java.getDeclaredField("id")
        field.isAccessible = true
        field.set(profile, masterProfileId)
        return profile
    }

    @Test
    fun `GET queue resolves the caller's profile and returns the day's entries`() {
        whenever(masterProfileService.getMasterProfileByUser(any())).thenReturn(testMasterProfile())
        whenever(waitlistService.getMasterQueueForDate(eq(masterProfileId), eq(LocalDate.of(2026, 3, 25)))).thenReturn(
            listOf(
                MasterWaitlistEntryDto(
                    id = UUID.randomUUID(), position = 1, clientId = UUID.randomUUID(), clientName = "Анна",
                    clientAvatarUrl = null, serviceId = UUID.randomUUID(), serviceName = "Маникюр",
                    desiredDate = LocalDate.of(2026, 3, 25), desiredTimeFrom = null, desiredTimeTo = null,
                    status = WaitlistEntryStatus.ACTIVE, offerExpiresAt = null,
                    createdAt = Instant.parse("2026-03-22T10:00:00Z"),
                ),
            ),
        )

        mockMvc.perform(get("/api/v1/app/masters/me/waitlist?date=2026-03-25").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data[0].position").value(1))
            .andExpect(jsonPath("$.data[0].clientName").value("Анна"))
            .andExpect(jsonPath("$.data[0].status").value("ACTIVE"))
    }

    @Test
    fun `POST offer triggers a queue offer and returns the outcome`() {
        whenever(masterProfileService.getMasterProfileByUser(any())).thenReturn(testMasterProfile())
        whenever(waitlistService.triggerOfferForDate(eq(masterProfileId), eq(LocalDate.of(2026, 3, 25))))
            .thenReturn(ManualOfferResultDto(ManualOfferStatus.OFFERED, "Анна"))

        mockMvc.perform(post("/api/v1/app/masters/me/waitlist/offer?date=2026-03-25").with(mockUser(Role.MASTER)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.success").value(true))
            .andExpect(jsonPath("$.data.status").value("OFFERED"))
            .andExpect(jsonPath("$.data.offeredClientName").value("Анна"))
    }
}
