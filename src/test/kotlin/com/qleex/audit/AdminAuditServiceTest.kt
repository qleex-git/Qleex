package com.qleex.audit

import com.qleex.security.ClientIpResolver
import com.qleex.testUser
import com.qleex.users.enums.Role
import jakarta.servlet.http.HttpServletRequest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.slf4j.MDC
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.ValueOperations
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.util.UUID

class AdminAuditServiceTest {

    private val auditService: AuditService = mock()
    private val clientIpResolver: ClientIpResolver = mock()
    private val objectMapper = ObjectMapper()
    private val valueOps: ValueOperations<String, String> = mock {
        on { setIfAbsent(any(), any(), any<Duration>()) } doReturn true
    }
    private val redisTemplate: StringRedisTemplate = mock {
        on { opsForValue() } doReturn valueOps
    }
    private val adminAuditService = AdminAuditService(auditService, clientIpResolver, objectMapper, redisTemplate)

    private val actorId = UUID.fromString("00000000-0000-0000-0000-000000000099")
    private val actor = testUser(id = actorId, role = Role.ADMIN)

    private fun mockRequest(): HttpServletRequest = mock {
        on { method } doReturn "PATCH"
        on { requestURI } doReturn "/api/v1/admin/users/123/role"
        on { getHeader("User-Agent") } doReturn "TestAgent/1.0"
    }

    // AuditService.log param order: action, actorId, entityType, entityId, metadata, ipAddress, userAgent, reason, requestId

    @Test
    fun `logDangerousAction logs with reason and old-new values`() {
        val request = mockRequest()
        whenever(clientIpResolver.resolve(request)).thenReturn("10.0.0.1")
        MDC.put("requestId", "req-123")

        adminAuditService.logDangerousAction(
            action = "CHANGE_USER_ROLE", actor = actor, request = request,
            entityType = "USER", entityId = "user-1", reason = "Promoting to master",
            oldValue = "CLIENT", newValue = "MASTER",
        )

        verify(auditService).log(
            action = eq("CHANGE_USER_ROLE"),
            actorId = eq(actorId),
            entityType = eq("USER"),
            entityId = eq("user-1"),
            metadata = argThat { contains("oldValue") && contains("CLIENT") && contains("MASTER") },
            ipAddress = eq("10.0.0.1"),
            userAgent = eq("TestAgent/1.0"),
            reason = eq("Promoting to master"),
            requestId = eq("req-123"),
        )
        MDC.remove("requestId")
    }

    @Test
    fun `logDangerousAction without old-new omits those fields from metadata`() {
        val request = mockRequest()
        whenever(clientIpResolver.resolve(request)).thenReturn("10.0.0.1")

        adminAuditService.logDangerousAction(
            action = "RETRY_PAYOUT", actor = actor, request = request,
            entityType = "PAYOUT", entityId = "payout-1", reason = "Retry after failure",
        )

        verify(auditService).log(
            action = eq("RETRY_PAYOUT"),
            actorId = eq(actorId),
            entityType = eq("PAYOUT"),
            entityId = eq("payout-1"),
            metadata = argThat { !contains("oldValue") && !contains("newValue") },
            ipAddress = eq("10.0.0.1"),
            userAgent = eq("TestAgent/1.0"),
            reason = eq("Retry after failure"),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `logWriteAction logs without reason`() {
        val request = mockRequest()
        whenever(clientIpResolver.resolve(request)).thenReturn("10.0.0.1")

        adminAuditService.logWriteAction(
            action = "TOGGLE_FEATURED", actor = actor, request = request,
            entityType = "MASTER_PROFILE", entityId = "master-1",
        )

        verify(auditService).log(
            action = eq("TOGGLE_FEATURED"),
            actorId = eq(actorId),
            entityType = eq("MASTER_PROFILE"),
            entityId = eq("master-1"),
            metadata = argThat { contains("actorRole") && contains("ADMIN") },
            ipAddress = eq("10.0.0.1"),
            userAgent = eq("TestAgent/1.0"),
            reason = isNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `logWriteActionWithDetails includes custom details in metadata`() {
        val request = mockRequest()
        whenever(clientIpResolver.resolve(request)).thenReturn("10.0.0.1")
        MDC.put("requestId", "req-456")

        adminAuditService.logWriteActionWithDetails(
            action = "SET_SERVICE_CATEGORY", actor = actor, request = request,
            entityType = "MASTER_SERVICE", entityId = "service-1",
            details = mapOf(
                "oldCategory" to null,
                "newCategory" to "HAIRCUTS",
                "isOverwrite" to false,
                "serviceName" to "Стрижка",
            ),
        )

        verify(auditService).log(
            action = eq("SET_SERVICE_CATEGORY"),
            actorId = eq(actorId),
            entityType = eq("MASTER_SERVICE"),
            entityId = eq("service-1"),
            metadata = argThat {
                contains("actorRole") && contains("ADMIN") &&
                    contains("newCategory") && contains("HAIRCUTS") &&
                    contains("serviceName") && contains("Стрижка") &&
                    contains("isOverwrite")
            },
            ipAddress = eq("10.0.0.1"),
            userAgent = eq("TestAgent/1.0"),
            reason = isNull(),
            requestId = eq("req-456"),
        )
        MDC.remove("requestId")
    }

    @Test
    fun `logSensitiveRead logs lightweight audit`() {
        val request = mockRequest()
        whenever(clientIpResolver.resolve(request)).thenReturn("10.0.0.1")

        adminAuditService.logSensitiveRead(
            action = "VIEW_PAYMENT_PROVIDER_STATE", actor = actor, request = request,
            entityType = "PAYMENT", entityId = "payment-1",
        )

        verify(auditService).log(
            action = eq("VIEW_PAYMENT_PROVIDER_STATE"),
            actorId = eq(actorId),
            entityType = eq("PAYMENT"),
            entityId = eq("payment-1"),
            metadata = isNull(),
            ipAddress = eq("10.0.0.1"),
            userAgent = eq("TestAgent/1.0"),
            reason = isNull(),
            requestId = anyOrNull(),
        )
    }

    @Test
    fun `logSensitiveRead is throttled within the dedup window`() {
        val request = mockRequest()
        whenever(clientIpResolver.resolve(request)).thenReturn("10.0.0.1")
        // First call newly sets the key (record), second is a dup within TTL (skip).
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenReturn(true, false)

        adminAuditService.logSensitiveRead("VIEW_CLIENT_ANALYTICS", actor, request, "USER", "u-1")
        adminAuditService.logSensitiveRead("VIEW_CLIENT_ANALYTICS", actor, request, "USER", "u-1")

        verify(auditService, times(1)).log(
            action = eq("VIEW_CLIENT_ANALYTICS"), actorId = eq(actorId), entityType = eq("USER"),
            entityId = eq("u-1"), metadata = isNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = isNull(), requestId = anyOrNull(),
        )
    }

    @Test
    fun `logSensitiveRead records when redis is unavailable (fail-open)`() {
        val request = mockRequest()
        whenever(clientIpResolver.resolve(request)).thenReturn("10.0.0.1")
        whenever(valueOps.setIfAbsent(any(), any(), any<Duration>())).thenThrow(RuntimeException("redis down"))

        adminAuditService.logSensitiveRead("VIEW_CLIENT_ANALYTICS", actor, request, "USER", "u-2")

        verify(auditService, times(1)).log(
            action = eq("VIEW_CLIENT_ANALYTICS"), actorId = eq(actorId), entityType = eq("USER"),
            entityId = eq("u-2"), metadata = isNull(), ipAddress = anyOrNull(), userAgent = anyOrNull(),
            reason = isNull(), requestId = anyOrNull(),
        )
    }
}
