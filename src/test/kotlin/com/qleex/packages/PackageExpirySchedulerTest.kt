package com.qleex.packages

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.entity.ServicePackage
import com.qleex.packages.enums.ClientPackageStatus
import com.qleex.packages.repository.ClientPackageRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.*

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PackageExpirySchedulerTest {

    @Mock lateinit var clientPackageRepository: ClientPackageRepository
    @Mock lateinit var executor: ScheduledJobExecutor

    private val fixedNow = Instant.parse("2026-03-22T04:00:00Z")
    private val clock = Clock.fixed(fixedNow, ZoneId.of("UTC"))

    private lateinit var scheduler: PackageExpiryScheduler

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

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = PackageExpiryScheduler(clientPackageRepository, executor, clock)
    }

    @Test
    fun `expirePackages marks expired ACTIVE packages`() {
        val profile = testMasterProfile()
        val svc = testMasterService(profile)
        val pkg = ServicePackage(
            master = profile, service = svc, name = "5 Sessions",
            sessionsTotal = 5, priceKopecks = 600000, validDays = 90,
        )
        setId(pkg, packageId)

        val cp = ClientPackage(
            client = clientUser, packageDef = pkg, master = profile, service = svc,
            sessionsTotal = 5, sessionsRemaining = 3, priceKopecks = 600000,
            status = ClientPackageStatus.ACTIVE,
            expiresAt = fixedNow.minus(Duration.ofDays(1)),
        )
        setId(cp, clientPackageId)

        whenever(clientPackageRepository.findExpired(eq(ClientPackageStatus.ACTIVE), any()))
            .thenReturn(listOf(cp))
        whenever(clientPackageRepository.saveAll(any<List<ClientPackage>>()))
            .thenAnswer { it.getArgument<List<ClientPackage>>(0) }

        scheduler.expirePackages()

        assertEquals(ClientPackageStatus.EXPIRED, cp.status)
        verify(clientPackageRepository).saveAll(listOf(cp))
    }

    @Test
    fun `expirePackages skips COMPLETED packages`() {
        whenever(clientPackageRepository.findExpired(eq(ClientPackageStatus.ACTIVE), any()))
            .thenReturn(emptyList())

        scheduler.expirePackages()

        // saveAll is called with empty list — no packages modified
        verify(clientPackageRepository).findExpired(eq(ClientPackageStatus.ACTIVE), any())
        verify(clientPackageRepository).saveAll(emptyList<ClientPackage>())
    }
}
