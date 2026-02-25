package com.qlee

import com.qlee.users.entity.User
import com.qlee.users.enums.Role
import com.qlee.users.enums.UserStatus
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.test.context.support.WithSecurityContext
import org.springframework.security.test.context.support.WithSecurityContextFactory
import java.time.Instant
import java.util.UUID

/**
 * Custom security annotation that sets up a User principal (not UserDetails).
 * Needed because @WithMockUser creates a String principal, but our controllers
 * use @AuthenticationPrincipal User.
 */
@Retention(AnnotationRetention.RUNTIME)
@WithSecurityContext(factory = WithMockQleeUserSecurityContextFactory::class)
annotation class WithMockQleeUser(
    val role: Role = Role.CLIENT,
    val userId: String = "00000000-0000-0000-0000-000000000001",
)

class WithMockQleeUserSecurityContextFactory : WithSecurityContextFactory<WithMockQleeUser> {
    override fun createSecurityContext(annotation: WithMockQleeUser): SecurityContext {
        val user = testUser(
            id = UUID.fromString(annotation.userId),
            role = annotation.role,
        )
        val auth = UsernamePasswordAuthenticationToken(
            user,
            null,
            listOf(SimpleGrantedAuthority("ROLE_${annotation.role.name}")),
        )
        return SecurityContextHolder.createEmptyContext().apply { authentication = auth }
    }
}

fun testUser(
    id: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001"),
    role: Role = Role.CLIENT,
    status: UserStatus = UserStatus.ACTIVE,
    telegramChatId: Long? = null,
    createdAt: Instant = Instant.parse("2025-01-01T00:00:00Z"),
): User = User(
    role = role,
    status = status,
    telegramChatId = telegramChatId,
    createdAt = createdAt,
).apply {
    // Set the id via reflection since it's val with @GeneratedValue
    val idField = User::class.java.getDeclaredField("id")
    idField.isAccessible = true
    idField.set(this, id)
}
