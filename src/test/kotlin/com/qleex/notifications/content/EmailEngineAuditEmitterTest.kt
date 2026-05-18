package com.qleex.notifications.content

import com.qleex.audit.AuditService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

/**
 * Behavioural contract for [EmailEngineAuditEmitter]:
 *  - baseline state (MJML + empty overrides) → NO audit emission.
 *  - non-baseline default engine → emit EMAIL_ENGINE_FLIPPED with current state.
 *  - override map populated → emit EMAIL_ENGINE_FLIPPED with overrides in metadata.
 *  - both default flipped AND overrides populated → single combined emission.
 *  - metadata is RFC 8259-valid JSON with `engine` and `overrides` keys.
 *  - hash-chain participation is action-agnostic in V25 (verified separately
 *    in the AuditEvent integration tests); this test only pins the emitter
 *    contract — the AuditService boundary.
 */
class EmailEngineAuditEmitterTest {

    private val auditService: AuditService = mock()

    private fun emitter(
        engine: EmailEngine = EmailEngine.MJML,
        overrides: Map<String, EmailEngine> = emptyMap(),
    ): EmailEngineAuditEmitter {
        val props = EmailEngineProperties().also {
            it.engine = engine
            it.engineByTemplate = overrides
        }
        return EmailEngineAuditEmitter(props, auditService)
    }

    @Test
    fun `baseline (MJML default, empty overrides) — emits NOTHING`() {
        emitter(engine = EmailEngine.MJML, overrides = emptyMap()).emitBootSnapshot()
        verify(auditService, never()).log(
            any(), anyOrNull(), anyOrNull(), anyOrNull(),
            anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(), anyOrNull(),
        )
    }

    @Test
    fun `default engine flipped to REACT_EMAIL — emits EMAIL_ENGINE_FLIPPED`() {
        emitter(engine = EmailEngine.REACT_EMAIL, overrides = emptyMap()).emitBootSnapshot()

        val metadataCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = eq(EmailEngineFlag.ACTION_ENGINE_FLIPPED),
            actorId = anyOrNull(),
            entityType = eq("email_engine_config"),
            entityId = eq("global"),
            metadata = metadataCaptor.capture(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals(
            """{"engine":"REACT_EMAIL","overrides":{}}""",
            metadataCaptor.firstValue,
        )
    }

    @Test
    fun `override map populated (default still MJML) — emits EMAIL_ENGINE_FLIPPED with overrides`() {
        emitter(
            engine = EmailEngine.MJML,
            overrides = mapOf("otp-login" to EmailEngine.REACT_EMAIL),
        ).emitBootSnapshot()

        val metadataCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = eq(EmailEngineFlag.ACTION_ENGINE_FLIPPED),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = metadataCaptor.capture(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        assertEquals(
            """{"engine":"MJML","overrides":{"otp-login":"REACT_EMAIL"}}""",
            metadataCaptor.firstValue,
        )
    }

    @Test
    fun `both default flipped AND overrides populated — single combined emission`() {
        // Phase 3 cutover steady state: default = REACT_EMAIL, with surgical
        // per-template rollbacks held on MJML (e.g. receipts during the
        // 30-day post-payments-flip caution window).
        emitter(
            engine = EmailEngine.REACT_EMAIL,
            overrides = mapOf(
                "payment-receipt" to EmailEngine.MJML,
                "refund-receipt" to EmailEngine.MJML,
                "tip-receipt" to EmailEngine.MJML,
            ),
        ).emitBootSnapshot()

        val metadataCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = eq(EmailEngineFlag.ACTION_ENGINE_FLIPPED),
            actorId = anyOrNull(),
            entityType = anyOrNull(),
            entityId = anyOrNull(),
            metadata = metadataCaptor.capture(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
        val metadata = metadataCaptor.firstValue!!
        // Order-stable assertion: engine first, then overrides in insertion order.
        assertEquals(
            """{"engine":"REACT_EMAIL","overrides":{"payment-receipt":"MJML","refund-receipt":"MJML","tip-receipt":"MJML"}}""",
            metadata,
        )
    }

    @Test
    fun `metadata is RFC-8259 valid JSON — parseable by a strict parser`() {
        // Defence-in-depth: hand-built JSON serialization in the emitter
        // is correct ONLY if every override-key escape-path produces valid
        // JSON. Strict parse here catches the silent-bad-output footgun.
        emitter(
            engine = EmailEngine.REACT_EMAIL,
            overrides = mapOf(
                "otp-login" to EmailEngine.MJML,
                "booking-confirmed" to EmailEngine.REACT_EMAIL,
            ),
        ).emitBootSnapshot()

        val metadataCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = any(), actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = metadataCaptor.capture(),
            ipAddress = anyOrNull(), userAgent = anyOrNull(), reason = anyOrNull(), requestId = anyOrNull(),
        )
        // Use Jackson 3.x (project dep) to round-trip. Any non-RFC-8259
        // shape throws JsonParseException.
        val mapper = tools.jackson.databind.json.JsonMapper.builder().build()
        val node = mapper.readTree(metadataCaptor.firstValue!!)
        assertEquals("REACT_EMAIL", node.path("engine").asText(null))
        assertEquals("MJML", node.path("overrides").path("otp-login").asText(null))
        assertEquals("REACT_EMAIL", node.path("overrides").path("booking-confirmed").asText(null))
    }

    @Test
    fun `reason text mentions ADR 0012 + Phase 6_6 for SRE forensics`() {
        emitter(engine = EmailEngine.REACT_EMAIL).emitBootSnapshot()
        val reasonCaptor = argumentCaptor<String>()
        verify(auditService).log(
            action = any(), actorId = anyOrNull(), entityType = anyOrNull(), entityId = anyOrNull(),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = reasonCaptor.capture(),
            requestId = anyOrNull(),
        )
        val reason = reasonCaptor.firstValue!!
        assertTrue(
            reason.contains("ADR 0012") && reason.contains("Phase 6.6"),
            "Expected reason to reference the originating ADR and phase for searchable forensics; got: $reason",
        )
    }
}
