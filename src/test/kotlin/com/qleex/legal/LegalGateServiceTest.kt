package com.qleex.legal

import com.qleex.common.exception.BusinessRuleException
import com.qleex.legal.entity.LegalDocument
import com.qleex.legal.enums.LegalDocumentType
import com.qleex.legal.repository.LegalDocumentRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Sprint 1C — Guardrail 1 (no user creates without acceptance) negative-path
 * matrix. Asserts every defect path throws BusinessRuleException with a
 * meaningful message, and the happy path returns the resolved doc list.
 */
@ExtendWith(MockitoExtension::class)
class LegalGateServiceTest {

    @Mock lateinit var documentRepository: LegalDocumentRepository

    private lateinit var gate: LegalGateService

    private val termsId = UUID.randomUUID()
    private val privacyId = UUID.randomUUID()
    private val pdId = UUID.randomUUID()
    private val ageId = UUID.randomUUID()

    private val termsDoc = doc(termsId, LegalDocumentType.TERMS)
    private val privacyDoc = doc(privacyId, LegalDocumentType.PRIVACY)
    private val pdDoc = doc(pdId, LegalDocumentType.PD_CONSENT)
    private val ageDoc = doc(ageId, LegalDocumentType.AGE_DECLARATION)

    @BeforeEach
    fun setup() {
        gate = LegalGateService(documentRepository)
    }

    private fun doc(id: UUID, type: LegalDocumentType, version: Int = 1) = LegalDocument(
        type = type,
        version = version,
        locale = "ru",
        effectiveAt = Instant.now(),
        contentHash = "h",
        contentUrl = "/legal/${type.name.lowercase()}",
        id = id,
    )

    private fun stubAllCurrent() {
        whenever(documentRepository.findCurrent(LegalDocumentType.TERMS, "ru")).thenReturn(termsDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.PRIVACY, "ru")).thenReturn(privacyDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.PD_CONSENT, "ru")).thenReturn(pdDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.AGE_DECLARATION, "ru")).thenReturn(ageDoc)
    }

    @Test
    fun `happy path — all 4 mandatory IDs accepted`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, pdDoc, ageDoc))
        stubAllCurrent()

        val result = gate.assertAcceptanceComplete(
            acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
            ageDeclared = true,
            birthDate = null,
        )

        assertEquals(4, result.size)
    }

    @Test
    fun `rejects when ageDeclared is false`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
                ageDeclared = false,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("18"))
    }

    @Test
    fun `rejects when birthDate is sub-18`() {
        val tenYearsAgo = LocalDate.now().minusYears(10)
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
                ageDeclared = true,
                birthDate = tenYearsAgo,
            )
        }
        assertEquals(true, ex.message?.contains("18"))
    }

    @Test
    fun `rejects when birthDate is in the future`() {
        val tomorrow = LocalDate.now().plusDays(1)
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
                ageDeclared = true,
                birthDate = tomorrow,
            )
        }
        assertEquals(true, ex.message?.contains("будущ"))
    }

    @Test
    fun `accepts when birthDate is null and ageDeclared is true`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, pdDoc, ageDoc))
        stubAllCurrent()

        val result = gate.assertAcceptanceComplete(
            acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
            ageDeclared = true,
            birthDate = null,
        )

        assertEquals(4, result.size)
    }

    @Test
    fun `rejects when acceptedDocumentIds is empty`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = emptyList(),
                ageDeclared = true,
                birthDate = null,
            )
        }
        val msg = ex.message ?: ""
        assertEquals(true, msg.contains("обязательн") || msg.contains("персональн"))
    }

    @Test
    fun `rejects when an accepted document ID does not resolve`() {
        val unknownId = UUID.randomUUID()
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, pdDoc))

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId, unknownId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("не найдены"))
    }

    @Test
    fun `rejects when TERMS missing from accepted set`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(privacyDoc, pdDoc, ageDoc))
        stubAllCurrent()

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(privacyId, pdId, ageId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("TERMS"))
    }

    @Test
    fun `rejects when PRIVACY missing`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, pdDoc, ageDoc))
        stubAllCurrent()

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, pdId, ageId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("PRIVACY"))
    }

    @Test
    fun `rejects when PD_CONSENT missing`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, ageDoc))
        stubAllCurrent()

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, ageId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("PD_CONSENT"))
    }

    @Test
    fun `rejects when AGE_DECLARATION missing`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, pdDoc))
        stubAllCurrent()

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("AGE_DECLARATION"))
    }

    @Test
    fun `rejects when an accepted version is below current`() {
        val termsV2 = doc(termsId, LegalDocumentType.TERMS, version = 2)
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, pdDoc, ageDoc))
        whenever(documentRepository.findCurrent(LegalDocumentType.TERMS, "ru")).thenReturn(termsV2)
        whenever(documentRepository.findCurrent(LegalDocumentType.PRIVACY, "ru")).thenReturn(privacyDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.PD_CONSENT, "ru")).thenReturn(pdDoc)
        whenever(documentRepository.findCurrent(LegalDocumentType.AGE_DECLARATION, "ru")).thenReturn(ageDoc)

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("устаревший"))
    }

    @Test
    fun `rejects when no current document is published for a mandatory type`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, pdDoc, ageDoc))
        whenever(documentRepository.findCurrent(LegalDocumentType.TERMS, "ru")).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("не опубликован"))
    }

    @Test
    fun `accepts when birthDate is exactly 18 years ago`() {
        val today = LocalDate.now()
        val exactly18 = today.minusYears(18)
        whenever(documentRepository.findAllById(any<Iterable<UUID>>()))
            .thenReturn(listOf(termsDoc, privacyDoc, pdDoc, ageDoc))
        stubAllCurrent()

        val result = gate.assertAcceptanceComplete(
            acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
            ageDeclared = true,
            birthDate = exactly18,
        )

        assertEquals(4, result.size)
    }

    @Test
    fun `rejects when birthDate is one day short of 18`() {
        val almost18 = LocalDate.now().minusYears(18).plusDays(1)
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId, privacyId, pdId, ageId),
                ageDeclared = true,
                birthDate = almost18,
            )
        }
        assertEquals(true, ex.message?.contains("18"))
    }
}
