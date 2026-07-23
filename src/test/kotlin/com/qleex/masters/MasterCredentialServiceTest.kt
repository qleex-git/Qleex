package com.qleex.masters

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.dto.AddMasterCredentialDto
import com.qleex.masters.dto.ReorderCredentialsDto
import com.qleex.masters.dto.UpdateMasterCredentialDto
import com.qleex.masters.entity.MasterCredential
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.MasterCredentialKind
import com.qleex.masters.enums.ModerationStatus
import com.qleex.masters.repository.MasterCredentialRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MasterCredentialServiceTest {

    private val credentialRepo: MasterCredentialRepository = mock()
    private val masterProfileService: MasterProfileService = mock()
    private val profileRepo: MasterProfileRepository = mock()
    private val auditService: AuditService = mock()

    private val service = MasterCredentialService(
        masterCredentialRepository = credentialRepo,
        masterProfileRepository = profileRepo,
        storageService = mock(),
        cdnPurgeClient = mock(),
        masterProfileService = masterProfileService,
        s3ImageMagicBytesValidator = mock(),
        auditService = auditService,
        objectMapper = tools.jackson.databind.json.JsonMapper.builder().build(),
    )

    private val masterUser = testUser(role = Role.MASTER)
    private val profileId = UUID.fromString("00000000-0000-0000-0000-0000000000b0")
    private val c1 = UUID.fromString("00000000-0000-0000-0000-0000000000b1")
    private val c2 = UUID.fromString("00000000-0000-0000-0000-0000000000b2")
    private val c3 = UUID.fromString("00000000-0000-0000-0000-0000000000b3")

    private fun setId(entity: Any, id: UUID) {
        val f = entity.javaClass.getDeclaredField("id"); f.isAccessible = true; f.set(entity, id)
    }

    private fun profile(): MasterProfile {
        val pr = MasterProfile(user = masterUser, displayName = "M", city = "Moscow", timezone = "UTC")
        setId(pr, profileId)
        return pr
    }

    private fun credential(
        id: UUID,
        sort: Int,
        status: ModerationStatus = ModerationStatus.APPROVED,
    ): MasterCredential {
        val cr = MasterCredential(
            master = profile(),
            title = "Диплом",
            url = "https://cdn/$id.jpg",
            kind = MasterCredentialKind.DIPLOMA,
            sortOrder = sort,
            moderationStatus = status,
        )
        setId(cr, id)
        return cr
    }

    @Test
    fun `addCredential persists and returns the dto (no storage key path)`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        whenever(credentialRepo.countByMasterId(profileId)).thenReturn(0)
        whenever(credentialRepo.save(any<MasterCredential>())).thenAnswer {
            val cr = it.getArgument<MasterCredential>(0)
            setId(cr, c1)
            cr
        }

        val result = service.addCredential(
            masterUser,
            AddMasterCredentialDto(
                title = "Сертификат по колористике",
                kind = MasterCredentialKind.CERTIFICATE,
                url = "https://cdn/doc.jpg",
                issuer = "Wella",
                issuedYear = 2022,
            ),
        )

        assertEquals(c1, result.id)
        assertEquals("Сертификат по колористике", result.title)
        assertEquals("CERTIFICATE", result.kind)
        assertEquals("Wella", result.issuer)
        assertEquals(2022, result.issuedYear)
        verify(credentialRepo).save(any<MasterCredential>())
        verify(auditService).log(
            eq("CREDENTIAL_ADDED"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `addCredential enforces the 20-document cap`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        whenever(credentialRepo.countByMasterId(profileId)).thenReturn(20)

        assertThrows(BusinessRuleException::class.java) {
            service.addCredential(
                masterUser,
                AddMasterCredentialDto(title = "One too many", url = "https://cdn/x.jpg"),
            )
        }
        verify(credentialRepo, never()).save(any<MasterCredential>())
    }

    @Test
    fun `deleteCredential removes an owned document`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        val cred = credential(c1, 0)
        whenever(credentialRepo.findByIdAndMasterId(c1, profileId)).thenReturn(cred)

        service.deleteCredential(masterUser, c1)

        verify(credentialRepo).delete(cred)
        verify(auditService).log(
            eq("CREDENTIAL_DELETED"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `deleteCredential 404s when the document belongs to another master`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        whenever(credentialRepo.findByIdAndMasterId(c1, profileId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.deleteCredential(masterUser, c1)
        }
        verify(credentialRepo, never()).delete(any<MasterCredential>())
    }

    @Test
    fun `updateCredential rewrites metadata on an owned document`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        val cred = credential(c1, 0)
        whenever(credentialRepo.findByIdAndMasterId(c1, profileId)).thenReturn(cred)
        whenever(credentialRepo.save(any<MasterCredential>())).thenAnswer { it.getArgument<MasterCredential>(0) }

        val result = service.updateCredential(
            masterUser,
            c1,
            UpdateMasterCredentialDto(title = "Лицензия", kind = MasterCredentialKind.LICENSE, issuer = "Минздрав", issuedYear = 2020),
        )

        assertEquals("Лицензия", result.title)
        assertEquals("LICENSE", result.kind)
        assertEquals("Минздрав", result.issuer)
        assertEquals(2020, result.issuedYear)
        verify(auditService).log(
            eq("CREDENTIAL_UPDATED"), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `reorderCredentials rewrites sortOrder by index and returns non-rejected in new order`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        val credentials = listOf(credential(c1, 0), credential(c2, 1), credential(c3, 2))
        whenever(credentialRepo.findAllByMasterIdOrderBySortOrderAsc(profileId)).thenReturn(credentials)
        whenever(credentialRepo.saveAll(any<Iterable<MasterCredential>>()))
            .thenAnswer { it.getArgument<Iterable<MasterCredential>>(0).toList() }

        val result = service.reorderCredentials(masterUser, ReorderCredentialsDto(listOf(c3, c1, c2)))

        assertEquals(listOf(c3, c1, c2), result.map { it.id })
        assertEquals(0, credentials.first { it.id == c3 }.sortOrder)
        assertEquals(1, credentials.first { it.id == c1 }.sortOrder)
        assertEquals(2, credentials.first { it.id == c2 }.sortOrder)
    }

    @Test
    fun `reorderCredentials rejects a partial list (would collide sortOrder)`() {
        whenever(masterProfileService.getMasterProfileByUser(masterUser)).thenReturn(profile())
        whenever(credentialRepo.findAllByMasterIdOrderBySortOrderAsc(profileId))
            .thenReturn(listOf(credential(c1, 0), credential(c2, 1), credential(c3, 2)))

        assertThrows(BusinessRuleException::class.java) {
            service.reorderCredentials(masterUser, ReorderCredentialsDto(listOf(c3, c1))) // c2 omitted
        }
    }
}
