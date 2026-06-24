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

    private fun mkRt(
        userId: UUID,
        sessionId: UUID,
        rowId: UUID = UUID.randomUUID(),
        deviceId: String? = null,
        lastUsedAt: Instant? = null,
        createdAt: Instant = Instant.parse("2026-06-24T10:00:00Z"),
    ): RefreshToken {
        val rt = RefreshToken(
            user = testUser(id = userId),
            tokenHash = "h",
            deviceId = deviceId,
            expiresAt = Instant.parse("2026-06-25T10:00:00Z"),
            sessionId = sessionId,
            lastUsedAt = lastUsedAt,
            createdAt = createdAt,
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
    fun `listForUser collapses repeated logins from one device into a single freshest row`() {
        val older = mkRt(ownerId, UUID.randomUUID(), deviceId = "dev-A", createdAt = Instant.parse("2026-06-20T10:00:00Z"))
        val newer = mkRt(ownerId, currentSid, deviceId = "dev-A", createdAt = Instant.parse("2026-06-24T10:00:00Z"))
        val otherDevice = mkRt(ownerId, otherSid, deviceId = "dev-B", createdAt = Instant.parse("2026-06-23T10:00:00Z"))
        whenever(refreshTokenRepository.findAllByUserIdOrderByLastUsedAtDesc(ownerId))
            .thenReturn(listOf(older, newer, otherDevice))

        val result = svc.listForUser(ownerId)

        // dev-A collapses to its freshest row (newer); dev-B stays; order is freshest-first.
        assertThat(result).containsExactly(newer, otherDevice)
    }

    @Test
    fun `listForUser keeps every null-deviceId row (legacy rows can't be grouped)`() {
        val a = mkRt(ownerId, UUID.randomUUID(), deviceId = null, createdAt = Instant.parse("2026-06-24T10:00:00Z"))
        val b = mkRt(ownerId, UUID.randomUUID(), deviceId = null, createdAt = Instant.parse("2026-06-23T10:00:00Z"))
        whenever(refreshTokenRepository.findAllByUserIdOrderByLastUsedAtDesc(ownerId)).thenReturn(listOf(a, b))

        assertThat(svc.listForUser(ownerId)).containsExactly(a, b)
    }

    @Test
    fun `revokeOne device-scopes the delete so hidden siblings die too, keeping the current session`() {
        val rt = mkRt(ownerId, otherSid, deviceId = "dev-A")
        whenever(refreshTokenRepository.findById(any())).thenReturn(Optional.of(rt))

        svc.revokeOne(ownerId, rt.id!!, currentSid)

        verify(refreshTokenRepository).deleteByUserIdAndDeviceIdExceptSession(ownerId, "dev-A", currentSid)
        verify(refreshTokenRepository, never()).delete(any<RefreshToken>())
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
