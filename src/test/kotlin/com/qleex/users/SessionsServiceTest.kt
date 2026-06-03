package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.testUser
import com.qleex.users.entity.RefreshToken
import com.qleex.users.repository.RefreshTokenRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.time.Instant
import java.util.Optional
import java.util.UUID

class SessionsServiceTest {

    private lateinit var refreshTokenRepository: RefreshTokenRepository
    private lateinit var auditService: AuditService
    private lateinit var svc: SessionsService

    private val ownerId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val otherUserId = UUID.fromString("99999999-9999-9999-9999-999999999999")
    private val currentSid = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val otherSid = UUID.fromString("22222222-2222-2222-2222-222222222222")

    @BeforeEach
    fun setup() {
        refreshTokenRepository = mock()
        auditService = mock()
        svc = SessionsService(refreshTokenRepository, auditService)
    }

    private fun mkRt(userId: UUID, sessionId: UUID, rowId: UUID = UUID.randomUUID()): RefreshToken {
        val rt = RefreshToken(
            user = testUser(id = userId),
            tokenHash = "h",
            deviceId = null,
            expiresAt = Instant.parse("2026-06-25T10:00:00Z"),
            sessionId = sessionId,
            createdAt = Instant.now(),
        )
        val idField = RefreshToken::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(rt, rowId)
        return rt
    }

    @Test
    fun `revokeOne deletes and audits when not current`() {
        val rt = mkRt(ownerId, otherSid)
        whenever(refreshTokenRepository.findById(any())).thenReturn(Optional.of(rt))

        svc.revokeOne(ownerId, rt.id!!, currentSid)

        verify(refreshTokenRepository).delete(rt)
        verify(auditService).log(
            action = eq("SESSION_REVOKED"),
            actorId = eq(ownerId),
            entityType = eq("REFRESH_TOKEN"),
            entityId = eq(otherSid.toString()),
            metadata = anyOrNull(),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `revokeOne rejects current session`() {
        val rt = mkRt(ownerId, currentSid)
        whenever(refreshTokenRepository.findById(any())).thenReturn(Optional.of(rt))

        assertThatThrownBy { svc.revokeOne(ownerId, rt.id!!, currentSid) }
            .isInstanceOf(BusinessRuleException::class.java)
            .hasMessageContaining("/logout")

        verify(refreshTokenRepository, never()).delete(any<RefreshToken>())
    }

    @Test
    fun `revokeOne 404s on foreign-user row (no existence leak)`() {
        val rt = mkRt(otherUserId, otherSid)
        whenever(refreshTokenRepository.findById(any())).thenReturn(Optional.of(rt))

        assertThatThrownBy { svc.revokeOne(ownerId, rt.id!!, currentSid) }
            .isInstanceOf(NotFoundException::class.java)
    }

    @Test
    fun `revokeOne 404s on unknown row`() {
        whenever(refreshTokenRepository.findById(any())).thenReturn(Optional.empty())

        assertThatThrownBy { svc.revokeOne(ownerId, UUID.randomUUID(), currentSid) }
            .isInstanceOf(NotFoundException::class.java)
    }

    @Test
    fun `revokeOther deletes by repository helper and audits with count`() {
        whenever(refreshTokenRepository.deleteByUserIdExceptSession(ownerId, currentSid)).thenReturn(5)

        val deleted = svc.revokeOther(ownerId, currentSid)

        assertThat(deleted).isEqualTo(5)
        verify(auditService).log(
            action = eq("SESSIONS_REVOKED_OTHER"),
            actorId = eq(ownerId),
            entityType = eq("REFRESH_TOKEN"),
            entityId = eq(currentSid.toString()),
            metadata = eq("""{"deleted":5}"""),
            ipAddress = anyOrNull(),
            userAgent = anyOrNull(),
            reason = anyOrNull(),
            requestId = anyOrNull(),
        )
    }
}
