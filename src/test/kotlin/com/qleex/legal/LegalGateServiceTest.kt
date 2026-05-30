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
import org.mockito.kotlin.whenever
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/**
 * Sprint 1C — Guardrail 1 (no user creates without acceptance), iteration 2
 * (2026-05-24 slim consent UX). Asserts every defect path throws
 * BusinessRuleException with a meaningful message, and the happy path returns
 * the resolved doc list.
 *
 * Iteration 2 redefines mandatory: only PD_CONSENT click-wrap + birthDate ≥ 18
 * required at the gate. TERMS+PRIVACY are recorded server-side as browse-wrap
 * in AuthService.completePendingRegistration AFTER the gate succeeds, so they
 * never appear in this test's payloads.
 */
@ExtendWith(MockitoExtension::class)
class LegalGateServiceTest {

    @Mock lateinit var documentRepository: LegalDocumentRepository

    private lateinit var gate: LegalGateService

    private val pdId = UUID.randomUUID()
    private val pdDoc = doc(pdId, LegalDocumentType.PD_CONSENT)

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

    private fun adult(): LocalDate = LocalDate.now().minusYears(25)

    private fun stubCurrentPd(d: LegalDocument = pdDoc) {
        whenever(documentRepository.findCurrent(LegalDocumentType.PD_CONSENT, "ru")).thenReturn(d)
    }

    @Test
    fun `happy path — only PD_CONSENT accepted + adult birthDate`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(pdDoc))
        stubCurrentPd()

        val result = gate.assertAcceptanceComplete(
            acceptedDocumentIds = listOf(pdId),
            ageDeclared = true,
            birthDate = adult(),
        )

        assertEquals(1, result.size)
        assertEquals(LegalDocumentType.PD_CONSENT, result[0].type)
    }

    @Test
    fun `ageDeclared parameter is vestigial — false is accepted (server derives from DOB)`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(pdDoc))
        stubCurrentPd()

        val result = gate.assertAcceptanceComplete(
            acceptedDocumentIds = listOf(pdId),
            ageDeclared = false, // ignored
            birthDate = adult(),
        )

        assertEquals(1, result.size)
    }

    @Test
    fun `rejects when birthDate is sub-18`() {
        val tenYearsAgo = LocalDate.now().minusYears(10)
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(pdId),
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
                acceptedDocumentIds = listOf(pdId),
                ageDeclared = true,
                birthDate = tomorrow,
            )
        }
        assertEquals(true, ex.message?.contains("будущ"))
    }

    @Test
    fun `rejects when birthDate is null — now mandatory`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(pdId),
                ageDeclared = true,
                birthDate = null,
            )
        }
        assertEquals(true, ex.message?.contains("дату рождения"))
    }

    @Test
    fun `rejects when acceptedDocumentIds is empty`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = emptyList(),
                ageDeclared = true,
                birthDate = adult(),
            )
        }
        val msg = ex.message ?: ""
        assertEquals(true, msg.contains("персональн"))
    }

    @Test
    fun `rejects when an accepted document ID does not resolve`() {
        val unknownId = UUID.randomUUID()
        whenever(documentRepository.findAllById(any<Iterable<UUID>>())).thenReturn(emptyList())

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(unknownId),
                ageDeclared = true,
                birthDate = adult(),
            )
        }
        assertEquals(true, ex.message?.contains("не найдены"))
    }

    @Test
    fun `rejects when PD_CONSENT missing from payload`() {
        // Payload contains an unrelated doc (mock as TERMS row resolved by repo).
        val termsId = UUID.randomUUID()
        val termsDoc = doc(termsId, LegalDocumentType.TERMS)
        whenever(documentRepository.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(termsDoc))
        stubCurrentPd()

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(termsId),
                ageDeclared = true,
                birthDate = adult(),
            )
        }
        assertEquals(true, ex.message?.contains("PD_CONSENT"))
    }

    @Test
    fun `rejects when an accepted version is below current`() {
        val pdV2 = doc(pdId, LegalDocumentType.PD_CONSENT, version = 2)
        whenever(documentRepository.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(pdDoc))
        stubCurrentPd(pdV2)

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(pdId),
                ageDeclared = true,
                birthDate = adult(),
            )
        }
        assertEquals(true, ex.message?.contains("устаревший"))
    }

    @Test
    fun `rejects when no current document is published for PD_CONSENT`() {
        whenever(documentRepository.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(pdDoc))
        whenever(documentRepository.findCurrent(LegalDocumentType.PD_CONSENT, "ru")).thenReturn(null)

        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(pdId),
                ageDeclared = true,
                birthDate = adult(),
            )
        }
        assertEquals(true, ex.message?.contains("не опубликован"))
    }

    @Test
    fun `accepts when birthDate is exactly 18 years ago`() {
        val exactly18 = LocalDate.now().minusYears(18)
        whenever(documentRepository.findAllById(any<Iterable<UUID>>())).thenReturn(listOf(pdDoc))
        stubCurrentPd()

        val result = gate.assertAcceptanceComplete(
            acceptedDocumentIds = listOf(pdId),
            ageDeclared = true,
            birthDate = exactly18,
        )

        assertEquals(1, result.size)
    }

    @Test
    fun `rejects when birthDate is one day short of 18`() {
        val almost18 = LocalDate.now().minusYears(18).plusDays(1)
        val ex = assertThrows(BusinessRuleException::class.java) {
            gate.assertAcceptanceComplete(
                acceptedDocumentIds = listOf(pdId),
                ageDeclared = true,
                birthDate = almost18,
            )
        }
        assertEquals(true, ex.message?.contains("18"))
    }

    // ── assertAdult — deterministic boundary against a fixed clock ──────
    // "Today" pinned to 2026-05-30 so the 18th-birthday cutover is exact and
    // independent of wall-clock (the boundary is legally load-bearing).

    private val fixedToday = LocalDate.of(2026, 5, 30)

    private fun gateAt(today: LocalDate): LegalGateService {
        val clock = Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC)
        return LegalGateService(documentRepository, clock)
    }

    @Test
    fun `assertAdult accepts birthDate exactly 18 years before fixed today`() {
        // 2008-05-30 → turns 18 exactly on 2026-05-30.
        gateAt(fixedToday).assertAdult(fixedToday.minusYears(18))
    }

    @Test
    fun `assertAdult rejects birthDate one day short of 18 against fixed today`() {
        // 2008-05-31 → turns 18 on 2026-05-31, one day after pinned today.
        val almost18 = fixedToday.minusYears(18).plusDays(1)
        val ex = assertThrows(BusinessRuleException::class.java) {
            gateAt(fixedToday).assertAdult(almost18)
        }
        assertEquals(true, ex.message?.contains("18"))
    }

    @Test
    fun `assertAdult rejects a future birthDate against fixed today`() {
        val ex = assertThrows(BusinessRuleException::class.java) {
            gateAt(fixedToday).assertAdult(fixedToday.plusDays(1))
        }
        assertEquals(true, ex.message?.contains("будущ"))
    }
}
