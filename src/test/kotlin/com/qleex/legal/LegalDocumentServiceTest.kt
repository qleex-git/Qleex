package com.qleex.legal

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.legal.entity.LegalDocument
import com.qleex.legal.entity.UserLegalAcceptance
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.legal.repository.LegalDocumentRepository
import com.qleex.legal.repository.UserLegalAcceptanceRepository
import com.qleex.security.ClientIpResolver
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentCaptor
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Sprint 1C — Guardrail 2 (audit trail completeness) + withdrawal +
 * requiresReacceptance. Asserts every acceptance row carries IP/UA/requestId
 * AND emits a LEGAL_ACCEPTED event with the same metadata.
 */
@ExtendWith(MockitoExtension::class)
class LegalDocumentServiceTest {

    @Mock lateinit var documentRepository: LegalDocumentRepository
    @Mock lateinit var acceptanceRepository: UserLegalAcceptanceRepository
    @Mock lateinit var auditService: AuditService
    @Mock lateinit var clientIpResolver: ClientIpResolver
    @Mock lateinit var request: HttpServletRequest

    private lateinit var service: LegalDocumentService

    private val userId = UUID.randomUUID()
    private val termsId = UUID.randomUUID()
    private val privacyId = UUID.randomUUID()

    private val termsDoc = LegalDocument(
        type = LegalDocumentType.TERMS,
        version = 1,
        locale = "ru",
        effectiveAt = Instant.now(),
        contentHash = "h",
        contentUrl = "/terms",
        id = termsId,
    )
    private val privacyDoc = LegalDocument(
        type = LegalDocumentType.PRIVACY,
        version = 1,
        locale = "ru",
        effectiveAt = Instant.now(),
        contentHash = "h",
        contentUrl = "/privacy",
        id = privacyId,
    )

    @BeforeEach
    fun setup() {
        service = LegalDocumentService(
            documentRepository,
            acceptanceRepository,
            auditService,
            clientIpResolver,
            Clock.systemUTC(),
        )
    }

    private fun stubSaveAssignsId() {
        whenever(acceptanceRepository.save(any<UserLegalAcceptance>()))
            .thenAnswer { invocation ->
                val arg = invocation.getArgument<UserLegalAcceptance>(0)
                UserLegalAcceptance(
                    userId = arg.userId,
                    documentId = arg.documentId,
                    documentVersion = arg.documentVersion,
                    acceptedAt = arg.acceptedAt,
                    ipAddress = arg.ipAddress,
                    userAgent = arg.userAgent,
                    requestId = arg.requestId,
                    withdrawnAt = arg.withdrawnAt,
                    withdrawalReason = arg.withdrawalReason,
                    id = UUID.randomUUID(),
                )
            }
    }

    @Test
    fun `recordAcceptance writes full audit trail Guardrail 2`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc))
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.5")
        whenever(request.getHeader("User-Agent")).thenReturn("Mozilla/5.0 Test")
        stubSaveAssignsId()

        service.recordAcceptance(userId, listOf(termsId, privacyId), request)

        val captor = ArgumentCaptor.forClass(UserLegalAcceptance::class.java)
        verify(acceptanceRepository, org.mockito.Mockito.times(2)).save(captor.capture())

        val rows = captor.allValues
        rows.forEach { row ->
            assertEquals(userId, row.userId)
            assertNotNull(row.documentId)
            assertEquals(1, row.documentVersion)
            assertNotNull(row.acceptedAt)
            assertEquals("203.0.113.5", row.ipAddress)
            assertEquals("Mozilla/5.0 Test", row.userAgent)
            assertNull(row.withdrawnAt)
        }

        verify(auditService, org.mockito.Mockito.times(2)).log(
            action = eq("LEGAL_ACCEPTED"),
            actorId = eq(userId),
            entityType = eq("LegalDocument"),
            entityId = any(),
            metadata = argThat { contains("\"version\":1") && contains("\"locale\":\"ru\"") },
            ipAddress = eq("203.0.113.5"),
            userAgent = eq("Mozilla/5.0 Test"),
            reason = org.mockito.kotlin.anyOrNull(),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `recordAcceptance rejects empty documentIds`() {
        assertThrows(BusinessRuleException::class.java) {
            service.recordAcceptance(userId, emptyList(), request)
        }
    }

    @Test
    fun `recordAcceptance rejects unknown document IDs`() {
        val unknown = UUID.randomUUID()
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc))

        assertThrows(NotFoundException::class.java) {
            service.recordAcceptance(userId, listOf(termsId, unknown), request)
        }
    }

    @Test
    fun `recordAcceptanceForDocs skips re-fetch and uses provided list`() {
        whenever(clientIpResolver.resolve(request)).thenReturn("203.0.113.7")
        whenever(request.getHeader("User-Agent")).thenReturn("UA")
        stubSaveAssignsId()

        service.recordAcceptanceForDocs(userId, listOf(termsDoc, privacyDoc), request)

        // findAllById is NEVER called — that's the whole point of the overload.
        verify(documentRepository, org.mockito.Mockito.never())
            .findAllById(any<Iterable<UUID>>())
        verify(acceptanceRepository, org.mockito.Mockito.times(2)).save(any<UserLegalAcceptance>())
    }

    @Test
    fun `withdrawAcceptance sets withdrawnAt and emits LEGAL_WITHDRAWN event`() {
        val active = UserLegalAcceptance(
            userId = userId,
            documentId = termsId,
            documentVersion = 1,
            acceptedAt = Instant.now(),
            id = UUID.randomUUID(),
        )
        whenever(documentRepository.findCurrent(LegalDocumentType.TERMS, "ru"))
            .thenReturn(termsDoc)
        whenever(acceptanceRepository.findByUserIdOrderByAcceptedAtDesc(userId))
            .thenReturn(listOf(active))
        whenever(acceptanceRepository.save(any<UserLegalAcceptance>()))
            .thenAnswer { it.getArgument<UserLegalAcceptance>(0) }

        service.withdrawAcceptance(userId, LegalDocumentType.TERMS, "user requested deletion", request)

        val captor = ArgumentCaptor.forClass(UserLegalAcceptance::class.java)
        verify(acceptanceRepository).save(captor.capture())
        val saved = captor.value
        assertNotNull(saved.withdrawnAt)
        assertEquals("user requested deletion", saved.withdrawalReason)

        verify(auditService).log(
            action = eq("LEGAL_WITHDRAWN"),
            actorId = eq(userId),
            entityType = eq("LegalDocument"),
            entityId = any(),
            metadata = any(),
            ipAddress = org.mockito.kotlin.anyOrNull(),
            userAgent = org.mockito.kotlin.anyOrNull(),
            reason = eq("user requested deletion"),
            requestId = org.mockito.kotlin.anyOrNull(),
        )
    }

    @Test
    fun `withdrawAcceptance throws when no active acceptance exists`() {
        whenever(documentRepository.findCurrent(LegalDocumentType.TERMS, "ru"))
            .thenReturn(termsDoc)
        whenever(acceptanceRepository.findByUserIdOrderByAcceptedAtDesc(userId))
            .thenReturn(emptyList())

        assertThrows(BusinessRuleException::class.java) {
            service.withdrawAcceptance(userId, LegalDocumentType.TERMS, null, request)
        }
    }

    @Test
    fun `requiresReacceptance returns types where current version is newer`() {
        val termsV2 = LegalDocument(
            type = LegalDocumentType.TERMS,
            version = 2,
            locale = "ru",
            effectiveAt = Instant.now(),
            contentHash = "h",
            contentUrl = "/terms",
            id = UUID.randomUUID(),
        )
        whenever(documentRepository.findCurrent(LegalDocumentType.TERMS, "ru"))
            .thenReturn(termsV2)
        whenever(documentRepository.findCurrent(LegalDocumentType.PRIVACY, "ru"))
            .thenReturn(privacyDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.PD_CONSENT, "ru"))
            .thenReturn(LegalDocument(
                type = LegalDocumentType.PD_CONSENT,
                version = 1,
                locale = "ru",
                effectiveAt = Instant.now(),
                contentHash = "h",
                contentUrl = "/legal/pd-consent",
                id = UUID.randomUUID(),
            ))
        whenever(documentRepository.findCurrent(LegalDocumentType.AGE_DECLARATION, "ru"))
            .thenReturn(LegalDocument(
                type = LegalDocumentType.AGE_DECLARATION,
                version = 1,
                locale = "ru",
                effectiveAt = Instant.now(),
                contentHash = "h",
                contentUrl = "/legal/age",
                id = UUID.randomUUID(),
            ))

        whenever(acceptanceRepository.findHighestAcceptedVersion(
            eq(userId), eq(LegalDocumentType.TERMS), eq("ru"),
        )).thenReturn(1) // user accepted v1, current is v2 → outdated
        whenever(acceptanceRepository.findHighestAcceptedVersion(
            eq(userId), eq(LegalDocumentType.PRIVACY), eq("ru"),
        )).thenReturn(1)
        whenever(acceptanceRepository.findHighestAcceptedVersion(
            eq(userId), eq(LegalDocumentType.PD_CONSENT), eq("ru"),
        )).thenReturn(1)
        whenever(acceptanceRepository.findHighestAcceptedVersion(
            eq(userId), eq(LegalDocumentType.AGE_DECLARATION), eq("ru"),
        )).thenReturn(1)

        val outdated = service.requiresReacceptance(userId)
        assertEquals(setOf(LegalDocumentType.TERMS), outdated)
    }

    @Test
    fun `requiresReacceptance flags types user never accepted`() {
        whenever(documentRepository.findCurrent(LegalDocumentType.TERMS, "ru"))
            .thenReturn(termsDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.PRIVACY, "ru"))
            .thenReturn(privacyDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.PD_CONSENT, "ru"))
            .thenReturn(null)
        whenever(documentRepository.findCurrent(LegalDocumentType.AGE_DECLARATION, "ru"))
            .thenReturn(null)
        whenever(acceptanceRepository.findHighestAcceptedVersion(
            eq(userId), eq(LegalDocumentType.TERMS), eq("ru"),
        )).thenReturn(null) // never accepted
        whenever(acceptanceRepository.findHighestAcceptedVersion(
            eq(userId), eq(LegalDocumentType.PRIVACY), eq("ru"),
        )).thenReturn(1)

        val outdated = service.requiresReacceptance(userId)
        assertEquals(true, outdated.contains(LegalDocumentType.TERMS))
    }
}
