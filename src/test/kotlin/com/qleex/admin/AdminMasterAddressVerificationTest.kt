package com.qleex.admin

import com.qleex.admin.dto.VerifyAddressAction
import com.qleex.admin.dto.VerifyAddressDto
import com.qleex.audit.AdminAuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.fixtures.MasterTestFixtures
import com.qleex.masters.enums.AddressVerificationStatus
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.masters.repository.MasterPortfolioPhotoRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

/** Unit coverage for the admin address-verification action (Phase 1). */
class AdminMasterAddressVerificationTest {

    private val masterRepository: MasterProfileRepository = mock()
    private val portfolioPhotoRepository: MasterPortfolioPhotoRepository = mock()
    private val bookingRepository: com.qleex.bookings.repository.BookingRepository = mock()
    private val bookingLifecycleCommandService: com.qleex.bookings.BookingLifecycleCommandService = mock()
    private val notificationService: com.qleex.bot.NotificationService = mock()
    private val adminAuditService: AdminAuditService = mock()
    private val clock = Clock.fixed(Instant.parse("2026-06-11T10:00:00Z"), ZoneOffset.UTC)
    private val service = AdminMasterModerationService(
        masterRepository, portfolioPhotoRepository, bookingRepository,
        bookingLifecycleCommandService, notificationService, adminAuditService, clock,
    )

    private val masterId = UUID.fromString("00000000-0000-0000-0000-0000000000aa")
    private val actor = com.qleex.testUser(role = Role.ADMIN)
    private val request: HttpServletRequest = mock()

    private fun flaggedMaster() = MasterTestFixtures.masterProfile(id = masterId).apply {
        address = "Где-то без номера"
        geoSource = GeoSource.MANUAL
        precisionLevel = PrecisionLevel.NONE
        addressVerification = AddressVerificationStatus.NEEDS_VERIFICATION
    }

    @Test
    fun `APPROVE marks the address VERIFIED and audits old to new`() {
        val master = flaggedMaster()
        whenever(masterRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }

        service.verifyAddress(masterId, VerifyAddressDto(VerifyAddressAction.APPROVE, "looks fine"), actor, request)

        assertEquals(AddressVerificationStatus.VERIFIED, master.addressVerification)
        verify(adminAuditService).logDangerousAction(
            action = eq("VERIFY_MASTER_ADDRESS"), actor = any(), request = any(),
            entityType = eq("MASTER_PROFILE"), entityId = eq(masterId.toString()),
            reason = eq("looks fine"), oldValue = eq("NEEDS_VERIFICATION"), newValue = eq("VERIFIED"),
        )
    }

    @Test
    fun `SNAP writes corrected coords plus EXACT geocoder precision and VERIFIED`() {
        val master = flaggedMaster()
        whenever(masterRepository.findById(masterId)).thenReturn(Optional.of(master))
        whenever(masterRepository.save(any())).thenAnswer { it.arguments[0] }

        service.verifyAddress(
            masterId,
            VerifyAddressDto(
                action = VerifyAddressAction.SNAP, reason = "snapped to nearest",
                latitude = 55.7601, longitude = 37.6089,
                address = "Москва, ул. Тверская, д. 7",
            ),
            actor, request,
        )

        assertEquals(55.7601, master.latitude)
        assertEquals(37.6089, master.longitude)
        assertEquals(GeoSource.GEOCODER, master.geoSource)
        assertEquals(PrecisionLevel.EXACT, master.precisionLevel)
        assertEquals(AddressVerificationStatus.VERIFIED, master.addressVerification)
        assertEquals("Москва, ул. Тверская, д. 7", master.address)
    }

    @Test
    fun `SNAP without coordinates is rejected`() {
        val master = flaggedMaster()
        whenever(masterRepository.findById(masterId)).thenReturn(Optional.of(master))

        assertThrows(BusinessRuleException::class.java) {
            service.verifyAddress(masterId, VerifyAddressDto(VerifyAddressAction.SNAP, "no coords given"), actor, request)
        }
        verify(masterRepository, never()).save(any())
    }

    @Test
    fun `reason shorter than 5 chars is rejected`() {
        val master = flaggedMaster()
        whenever(masterRepository.findById(masterId)).thenReturn(Optional.of(master))

        assertThrows(BusinessRuleException::class.java) {
            service.verifyAddress(masterId, VerifyAddressDto(VerifyAddressAction.APPROVE, "ok"), actor, request)
        }
    }
}
