package com.qleex.packages

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.entity.ServicePackage
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.packages.repository.ClientPackageRepository
import com.qleex.packages.repository.ServicePackageRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Optional
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PackageIssueServiceTest {

    @Mock lateinit var servicePackageRepository: ServicePackageRepository
    @Mock lateinit var clientPackageRepository: ClientPackageRepository
    @Mock lateinit var masterProfileService: MasterProfileService
    @Mock lateinit var bookingRepository: BookingRepository
    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var auditService: AuditService

    private val clock = Clock.fixed(Instant.parse("2026-03-22T12:00:00Z"), ZoneId.of("UTC"))

    private val clientUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val otherMasterId = UUID.fromString("00000000-0000-0000-0000-000000000011")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val packageId = UUID.fromString("00000000-0000-0000-0000-000000000030")
    private val clientPackageId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val clientUser = testUser(id = clientUserId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun profile(id: UUID = masterId): MasterProfile =
        MasterProfile(user = masterUser, displayName = "Test Master", city = "Moscow").also { setId(it, id) }

    private fun pkg(owner: MasterProfile, active: Boolean = true): ServicePackage {
        val svc = MasterService(master = owner, name = "Haircut", priceKopecks = 150_000, durationMinutes = 60).also { setId(it, serviceId) }
        return ServicePackage(master = owner, service = svc, name = "5 Sessions", sessionsTotal = 5, priceKopecks = 600_000, validDays = 90, isActive = active)
            .also { setId(it, packageId) }
    }

    private fun service(enabled: Boolean = true) = PackageIssueService(
        servicePackageRepository, clientPackageRepository, masterProfileService, bookingRepository,
        userRepository, auditService, PackagesProperties(manualIssueEnabled = enabled), clock,
    )

    @BeforeEach
    fun setUp() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
    }

    @Test
    fun `404 when the manual-issue feature is off`() {
        assertThrows<NotFoundException> { service(enabled = false).issuePackage(masterUser, packageId, clientUserId) }
        verify(clientPackageRepository, never()).save(any())
    }

    @Test
    fun `issues an ACTIVE package to the master's own client (cash abonement, no payment)`() {
        whenever(servicePackageRepository.findById(packageId)).thenReturn(Optional.of(pkg(profile())))
        whenever(bookingRepository.existsByMasterIdAndClientIdAndStatusNot(masterId, clientUserId, BookingStatus.CANCELLED)).thenReturn(true)
        whenever(userRepository.findById(clientUserId)).thenReturn(Optional.of(clientUser))
        whenever(clientPackageRepository.save(any<ClientPackage>())).thenAnswer {
            (it.arguments[0] as ClientPackage).also { cp -> setId(cp, clientPackageId) }
        }

        val result = service().issuePackage(masterUser, packageId, clientUserId)

        assertEquals(5, result.sessionsTotal)
        assertEquals(5, result.sessionsRemaining)
        assertEquals(ClientPackageStatus.ACTIVE, result.status)
        verify(clientPackageRepository).save(
            argThat { client.id == clientUserId && master.id == masterId && sessionsRemaining == 5 && status == ClientPackageStatus.ACTIVE },
        )
    }

    @Test
    fun `404 for a package belonging to another master (no leak, no save)`() {
        whenever(servicePackageRepository.findById(packageId)).thenReturn(Optional.of(pkg(profile(otherMasterId))))

        assertThrows<NotFoundException> { service().issuePackage(masterUser, packageId, clientUserId) }
        verify(clientPackageRepository, never()).save(any())
    }

    @Test
    fun `404 for a client who is not this master's (no save)`() {
        whenever(servicePackageRepository.findById(packageId)).thenReturn(Optional.of(pkg(profile())))
        whenever(bookingRepository.existsByMasterIdAndClientId(masterId, clientUserId)).thenReturn(false)

        assertThrows<NotFoundException> { service().issuePackage(masterUser, packageId, clientUserId) }
        verify(clientPackageRepository, never()).save(any())
    }

    @Test
    fun `rejects an inactive package`() {
        whenever(servicePackageRepository.findById(packageId)).thenReturn(Optional.of(pkg(profile(), active = false)))

        assertThrows<BusinessRuleException> { service().issuePackage(masterUser, packageId, clientUserId) }
        verify(clientPackageRepository, never()).save(any())
    }
}
