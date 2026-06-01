package com.qleex.packages

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.MasterProfileService
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.packages.dto.CreateServicePackageDto
import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.entity.ServicePackage
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.packages.repository.ClientPackageRepository
import com.qleex.packages.repository.ServicePackageRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.*

@ExtendWith(MockitoExtension::class)
class PackageServiceTest {

    @Mock lateinit var servicePackageRepository: ServicePackageRepository

    @Mock lateinit var clientPackageRepository: ClientPackageRepository

    @Mock lateinit var masterServiceRepository: MasterServiceRepository

    @Mock lateinit var masterProfileService: MasterProfileService

    private lateinit var service: PackageService

    private val fixedNow = Instant.parse("2026-03-22T12:00:00Z")
    private val clock = Clock.fixed(fixedNow, ZoneId.of("UTC"))

    private val clientUserId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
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

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Test Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(profile: MasterProfile): MasterService {
        val svc = MasterService(master = profile, name = "Haircut", priceKopecks = 150000, durationMinutes = 60)
        setId(svc, serviceId)
        return svc
    }

    private fun testServicePackage(
        profile: MasterProfile,
        svc: MasterService,
        isActive: Boolean = true,
    ): ServicePackage {
        val pkg = ServicePackage(
            master = profile,
            service = svc,
            name = "5 Sessions",
            sessionsTotal = 5,
            priceKopecks = 600000,
            validDays = 90,
            isActive = isActive,
        )
        setId(pkg, packageId)
        return pkg
    }

    private fun testClientPackage(
        profile: MasterProfile,
        svc: MasterService,
        pkg: ServicePackage,
        sessionsRemaining: Int = 5,
        status: ClientPackageStatus = ClientPackageStatus.ACTIVE,
        expiresAt: Instant = fixedNow.plus(Duration.ofDays(90)),
    ): ClientPackage {
        val cp = ClientPackage(
            client = clientUser,
            packageDef = pkg,
            master = profile,
            service = svc,
            sessionsTotal = 5,
            sessionsRemaining = sessionsRemaining,
            priceKopecks = 600000,
            status = status,
            expiresAt = expiresAt,
        )
        setId(cp, clientPackageId)
        return cp
    }

    @BeforeEach
    fun setUp() {
        service = PackageService(
            servicePackageRepository, clientPackageRepository,
            masterServiceRepository, masterProfileService,
            com.qleex.payments.PaymentsFeatureFlag(com.qleex.payments.PaymentFlowProperties(enabled = true)),
            clock,
        )
    }

    // 1. createPackage_success
    @Test
    fun `createPackage creates package successfully`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val dto = CreateServicePackageDto(
            serviceId = serviceId, name = "5 Sessions",
            sessionsTotal = 5, price = 6000L, validDays = 90,
        )

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(servicePackageRepository.countByMasterIdAndIsActiveTrue(masterId)).thenReturn(0L)
        whenever(servicePackageRepository.save(any<ServicePackage>())).thenAnswer {
            val p = it.getArgument<ServicePackage>(0)
            setId(p, packageId)
            p
        }

        val result = service.createPackage(masterUser, dto)

        assertEquals(packageId, result.id)
        assertEquals("5 Sessions", result.name)
        assertEquals(5, result.sessionsTotal)
        assertEquals(6000L, result.price)
        assertEquals(1200L, result.pricePerSession)
        assertEquals(90, result.validDays)
        assertTrue(result.active)
    }

    // 2. createPackage_maxTwenty
    @Test
    fun `createPackage rejects when max 20 reached`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val dto = CreateServicePackageDto(
            serviceId = serviceId, name = "Package",
            sessionsTotal = 5, price = 6000L, validDays = 90,
        )

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(svc)
        whenever(servicePackageRepository.countByMasterIdAndIsActiveTrue(masterId)).thenReturn(20L)

        assertThrows<BusinessRuleException> {
            service.createPackage(masterUser, dto)
        }
    }

    // 3. createPackage_serviceNotFound
    @Test
    fun `createPackage throws when service not found`() {
        val profile = testMasterProfile()
        val dto = CreateServicePackageDto(
            serviceId = serviceId, name = "Package",
            sessionsTotal = 5, price = 6000L, validDays = 90,
        )

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(null)

        assertThrows<NotFoundException> {
            service.createPackage(masterUser, dto)
        }
    }

    // 4. updatePackage_success
    @Test
    fun `updatePackage updates fields successfully`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val dto = CreateServicePackageDto(
            serviceId = serviceId, name = "10 Sessions",
            sessionsTotal = 10, price = 10000L, validDays = 180,
        )

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(servicePackageRepository.findByIdAndMasterId(packageId, masterId)).thenReturn(pkg)
        whenever(servicePackageRepository.save(any<ServicePackage>())).thenAnswer { it.getArgument<ServicePackage>(0) }

        val result = service.updatePackage(masterUser, packageId, dto)

        assertEquals("10 Sessions", result.name)
        assertEquals(10, result.sessionsTotal)
        assertEquals(10000L, result.price)
        assertEquals(180, result.validDays)
    }

    // 5. deletePackage_softDelete
    @Test
    fun `deletePackage soft-deletes package`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)

        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile)
        whenever(servicePackageRepository.findByIdAndMasterId(packageId, masterId)).thenReturn(pkg)
        whenever(servicePackageRepository.save(any<ServicePackage>())).thenAnswer { it.getArgument<ServicePackage>(0) }

        service.deletePackage(masterUser, packageId)

        assertFalse(pkg.isActive)
        verify(servicePackageRepository).save(pkg)
    }

    // 6. purchasePackage_success
    @Test
    fun `purchasePackage creates client package`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)

        whenever(servicePackageRepository.findById(packageId)).thenReturn(Optional.of(pkg))
        whenever(clientPackageRepository.save(any<ClientPackage>())).thenAnswer {
            val cp = it.getArgument<ClientPackage>(0)
            setId(cp, clientPackageId)
            cp
        }

        val result = service.purchasePackage(clientUser, packageId)

        assertEquals(clientPackageId, result.id)
        assertEquals(5, result.sessionsTotal)
        assertEquals(5, result.sessionsRemaining)
        assertEquals(ClientPackageStatus.ACTIVE, result.status)
        assertEquals("5 Sessions", result.packageName)
        assertEquals("Haircut", result.serviceTitle)
    }

    // 7. purchasePackage_inactiveRejects
    @Test
    fun `purchasePackage rejects inactive package`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc, isActive = false)

        whenever(servicePackageRepository.findById(packageId)).thenReturn(Optional.of(pkg))

        assertThrows<BusinessRuleException> {
            service.purchasePackage(clientUser, packageId)
        }
    }

    // 8. consumeSession_success
    @Test
    fun `consumeSession decrements remaining`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(profile, svc, pkg, sessionsRemaining = 3)

        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)
        whenever(clientPackageRepository.save(any<ClientPackage>())).thenAnswer { it.getArgument<ClientPackage>(0) }

        val result = service.consumeSession(clientPackageId, masterId, serviceId)

        assertEquals(2, result.sessionsRemaining)
        assertEquals(ClientPackageStatus.ACTIVE, result.status)
    }

    // 9. consumeSession_exhausted_COMPLETED
    @Test
    fun `consumeSession sets COMPLETED when last session used`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(profile, svc, pkg, sessionsRemaining = 1)

        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)
        whenever(clientPackageRepository.save(any<ClientPackage>())).thenAnswer { it.getArgument<ClientPackage>(0) }

        val result = service.consumeSession(clientPackageId, masterId, serviceId)

        assertEquals(0, result.sessionsRemaining)
        assertEquals(ClientPackageStatus.COMPLETED, result.status)
        assertNotNull(result.completedAt)
    }

    // 10. consumeSession_expired_rejects
    @Test
    fun `consumeSession rejects expired package`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(
            profile, svc, pkg,
            expiresAt = fixedNow.minus(Duration.ofDays(1)),
        )

        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)

        assertThrows<BusinessRuleException> {
            service.consumeSession(clientPackageId, masterId, serviceId)
        }
    }

    // 11. consumeSession_wrongService_rejects
    @Test
    fun `consumeSession rejects wrong service`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(profile, svc, pkg)
        val wrongServiceId = UUID.fromString("00000000-0000-0000-0000-000000000099")

        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)

        assertThrows<BusinessRuleException> {
            service.consumeSession(clientPackageId, masterId, wrongServiceId)
        }
    }

    // 12. consumeSession_noRemaining_rejects
    @Test
    fun `consumeSession rejects when no remaining sessions`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(
            profile, svc, pkg,
            sessionsRemaining = 0,
            status = ClientPackageStatus.COMPLETED,
        )

        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)

        assertThrows<BusinessRuleException> {
            service.consumeSession(clientPackageId, masterId, serviceId)
        }
    }

    // 13. restoreSession_success
    @Test
    fun `restoreSession increments remaining`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(profile, svc, pkg, sessionsRemaining = 2)

        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)
        whenever(clientPackageRepository.save(any<ClientPackage>())).thenAnswer { it.getArgument<ClientPackage>(0) }

        service.restoreSession(clientPackageId)

        assertEquals(3, cp.sessionsRemaining)
        assertEquals(ClientPackageStatus.ACTIVE, cp.status)
    }

    // 14. restoreSession_idempotent
    @Test
    fun `restoreSession idempotent when already at max`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(profile, svc, pkg, sessionsRemaining = 5)

        whenever(clientPackageRepository.findByIdForUpdate(clientPackageId)).thenReturn(cp)

        service.restoreSession(clientPackageId)

        assertEquals(5, cp.sessionsRemaining)
        verify(clientPackageRepository, never()).save(any())
    }

    // 15. myPackages_returnsActive
    @Test
    fun `myPackages returns active client packages`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)
        val cp = testClientPackage(profile, svc, pkg)

        whenever(
            clientPackageRepository.findByClientIdAndStatusOrderByExpiresAtAsc(
                clientUserId, ClientPackageStatus.ACTIVE,
            ),
        ).thenReturn(listOf(cp))

        val result = service.myPackages(clientUser)

        assertEquals(1, result.size)
        assertEquals(clientPackageId, result[0].id)
    }

    // 16. getEligible_filtersCorrectly
    @Test
    fun `getEligibleForBooking filters expired and exhausted`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = testServicePackage(profile, svc)

        val validCp = testClientPackage(profile, svc, pkg, sessionsRemaining = 3)

        val expiredCpId = UUID.fromString("00000000-0000-0000-0000-000000000041")
        val expiredCp = ClientPackage(
            client = clientUser, packageDef = pkg, master = profile, service = svc,
            sessionsTotal = 5, sessionsRemaining = 3, priceKopecks = 600000,
            expiresAt = fixedNow.minus(Duration.ofDays(1)),
        )
        setId(expiredCp, expiredCpId)

        val exhaustedCpId = UUID.fromString("00000000-0000-0000-0000-000000000042")
        val exhaustedCp = ClientPackage(
            client = clientUser, packageDef = pkg, master = profile, service = svc,
            sessionsTotal = 5, sessionsRemaining = 0, priceKopecks = 600000,
            expiresAt = fixedNow.plus(Duration.ofDays(30)),
        )
        setId(exhaustedCp, exhaustedCpId)

        whenever(
            clientPackageRepository.findByClientIdAndMasterIdAndServiceIdAndStatus(
                clientUserId, masterId, serviceId, ClientPackageStatus.ACTIVE,
            ),
        ).thenReturn(listOf(validCp, expiredCp, exhaustedCp))

        val result = service.getEligibleForBooking(clientUserId, masterId, serviceId)

        assertEquals(1, result.size)
        assertEquals(clientPackageId, result[0].id)
    }
}
