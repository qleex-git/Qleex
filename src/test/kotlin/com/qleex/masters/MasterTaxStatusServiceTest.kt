package com.qleex.masters

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.DeclareTaxStatusDto
import com.qleex.masters.dto.MasterProfileDto
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.TaxStatus
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.security.ClientIpResolver
import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.Mockito.times
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterTaxStatusServiceTest {

    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var clientIpResolver: ClientIpResolver
    @Mock lateinit var masterProfileService: MasterProfileService
    @Mock lateinit var innVerificationService: com.qleex.fns.InnVerificationService
    @Mock lateinit var request: HttpServletRequest

    private lateinit var service: MasterTaxStatusService
    private lateinit var clock: Clock

    @BeforeEach
    fun setup() {
        clock = Clock.fixed(Instant.parse("2026-05-10T12:00:00Z"), ZoneOffset.UTC)
        service = MasterTaxStatusService(
            masterProfileRepository,
            auditService,
            clientIpResolver,
            masterProfileService,
            innVerificationService,
            clock,
        )
    }

    private fun masterFor(user: com.qleex.users.entity.User): MasterProfile {
        val p = MasterProfile(
            user = user,
            displayName = "Анна",
            city = "Москва",
        )
        val f = MasterProfile::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(p, UUID.randomUUID())
        return p
    }

    @Test
    fun `happy path NPD with 12-digit ИНН`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(masterProfileService.getMyProfile(user)).thenReturn(
            MasterProfileDto.from(profile, emptyList(), emptyList(), emptyList()),
        )
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.5")
        whenever(request.getHeader("User-Agent")).thenReturn("UA-test")

        service.declareTaxStatus(
            user,
            DeclareTaxStatusDto(taxStatus = TaxStatus.NPD, inn = "500100732259"),
            request,
        )

        assertEquals(TaxStatus.NPD, profile.taxStatus)
        assertEquals("500100732259", profile.inn)
        assertNotNull(profile.taxStatusDeclaredAt)
        verify(masterProfileRepository).save(profile)
    }

    @Test
    fun `happy path OOO with 10-digit ИНН`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(masterProfileService.getMyProfile(user)).thenReturn(
            MasterProfileDto.from(profile, emptyList(), emptyList(), emptyList()),
        )

        service.declareTaxStatus(
            user,
            DeclareTaxStatusDto(taxStatus = TaxStatus.OOO, inn = "7736207543"),
            request,
        )

        assertEquals(TaxStatus.OOO, profile.taxStatus)
        assertEquals("7736207543", profile.inn)
    }

    @Test
    fun `rejects when profile does not exist`() {
        val user = testUser(role = Role.MASTER)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.declareTaxStatus(
                user,
                DeclareTaxStatusDto(taxStatus = TaxStatus.NPD, inn = "500100732259"),
                request,
            )
        }
    }

    @Test
    fun `rejects taxStatus NOT_SET`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.declareTaxStatus(
                user,
                DeclareTaxStatusDto(taxStatus = TaxStatus.NOT_SET, inn = "500100732259"),
                request,
            )
        }
        assertEquals(true, ex.message?.contains("Выберите"))
    }

    @Test
    fun `rejects when taxStatus already set (immutable)`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user).apply {
            taxStatus = TaxStatus.NPD
            inn = "500100732259"
            taxStatusDeclaredAt = Instant.now(clock)
        }
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.declareTaxStatus(
                user,
                DeclareTaxStatusDto(taxStatus = TaxStatus.IP, inn = "500100732259"),
                request,
            )
        }
        assertEquals(true, ex.message?.contains("уже задана"))
    }

    @Test
    fun `rejects ИНН with bad checksum`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.declareTaxStatus(
                user,
                DeclareTaxStatusDto(taxStatus = TaxStatus.NPD, inn = "500100732250"),
                request,
            )
        }
        assertEquals(true, ex.message?.contains("контрольная сумма"))
    }

    @Test
    fun `rejects 10-digit ИНН with NPD (length-vs-form mismatch)`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.declareTaxStatus(
                user,
                DeclareTaxStatusDto(taxStatus = TaxStatus.NPD, inn = "7736207543"),
                request,
            )
        }
        assertEquals(true, ex.message?.contains("12 цифр"))
    }

    @Test
    fun `rejects 12-digit ИНН with OOO (length-vs-form mismatch)`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.declareTaxStatus(
                user,
                DeclareTaxStatusDto(taxStatus = TaxStatus.OOO, inn = "500100732259"),
                request,
            )
        }
        assertEquals(true, ex.message?.contains("10 цифр"))
    }

    @Test
    fun `emits MASTER_TAX_STATUS_DECLARED audit event with masked ИНН`() {
        val user = testUser(role = Role.MASTER)
        val profile = masterFor(user)
        whenever(masterProfileRepository.findByUserId(user.id!!)).thenReturn(profile)
        whenever(masterProfileRepository.save(any<MasterProfile>())).thenAnswer { it.getArgument<MasterProfile>(0) }
        whenever(masterProfileService.getMyProfile(user)).thenReturn(
            MasterProfileDto.from(profile, emptyList(), emptyList(), emptyList()),
        )
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.5")
        whenever(request.getHeader("User-Agent")).thenReturn("UA-test")

        service.declareTaxStatus(
            user,
            DeclareTaxStatusDto(taxStatus = TaxStatus.NPD, inn = "500100732259"),
            request,
        )

        val metadataCaptor = ArgumentCaptor.forClass(String::class.java)
        verify(auditService, times(1)).log(
            action = eq("MASTER_TAX_STATUS_DECLARED"),
            actorId = eq(user.id),
            entityType = eq("MasterProfile"),
            entityId = any(),
            metadata = metadataCaptor.capture(),
            ipAddress = eq("203.0.113.5"),
            userAgent = eq("UA-test"),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
        val metadata = metadataCaptor.value
        assertEquals(true, metadata.contains("\"taxStatus\":\"NPD\""))
        // Masked: first 4 (5001) + asterisks + last 2 (59)
        assertEquals(true, metadata.contains("5001") && metadata.contains("*") && metadata.contains("59"))
        // Full ИНН must NOT appear in audit metadata.
        assertEquals(false, metadata.contains("500100732259"))
    }
}
