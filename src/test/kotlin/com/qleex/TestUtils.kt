package com.qleex

import com.qleex.auth.AccountContext
import com.qleex.security.RolePermissions
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Import
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContext
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.test.context.support.WithSecurityContext
import org.springframework.security.test.context.support.WithSecurityContextFactory
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import java.time.Instant
import java.util.UUID

/**
 * Registers AuthenticationPrincipalArgumentResolver for @WebMvcTest.
 * Spring Boot 4's @WebMvcTest with addFilters=false does not auto-register it.
 * Import this in every @WebMvcTest class: @Import(TestSecurityArgumentResolver::class)
 *
 * It also pulls in [com.qleex.common.config.JacksonConfig], because a @WebMvcTest slice does not
 * load user configuration OR user auto-configuration: without it the slice would serialise Kotlin
 * `isX` booleans differently from the running application (`isActive` vs `active`), so every JSON
 * assertion here would be testing a contract production does not have.
 */
@TestConfiguration
@Import(com.qleex.common.config.JacksonConfig::class)
@EnableMethodSecurity
class TestSecurityArgumentResolver : WebMvcConfigurer {
    override fun addArgumentResolvers(resolvers: MutableList<HandlerMethodArgumentResolver>) {
        resolvers.add(AuthenticationPrincipalArgumentResolver())
    }
}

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
            buildAuthorities(annotation.role),
        )
        return SecurityContextHolder.createEmptyContext().apply { authentication = auth }
    }
}

/**
 * MockMvc request post-processor that sets @AuthenticationPrincipal User.
 * Sets SecurityContextHolder directly so AuthenticationPrincipalArgumentResolver
 * can resolve the principal even with addFilters = false.
 */
fun mockUser(
    role: Role = Role.CLIENT,
    userId: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001"),
): org.springframework.test.web.servlet.request.RequestPostProcessor =
    org.springframework.test.web.servlet.request.RequestPostProcessor { request ->
        val user = testUser(id = userId, role = role)
        val auth = UsernamePasswordAuthenticationToken(
            user, null, buildAuthorities(role),
        )
        SecurityContextHolder.getContext().authentication = auth
        request
    }

fun buildAuthorities(role: Role): List<SimpleGrantedAuthority> = buildList {
    add(SimpleGrantedAuthority("ROLE_${role.name}"))
    if (role.isStaff) add(SimpleGrantedAuthority("STAFF"))
    RolePermissions.forRole(role).forEach { add(SimpleGrantedAuthority("PERM_${it.name}")) }
}

fun testUser(
    id: UUID = UUID.fromString("00000000-0000-0000-0000-000000000001"),
    role: Role = Role.CLIENT,
    status: UserStatus = UserStatus.ACTIVE,
    name: String? = null,
    telegramClientChatId: Long? = null,
    telegramMasterChatId: Long? = null,
    accountContext: AccountContext = if (role == Role.MASTER) AccountContext.MASTER else AccountContext.CLIENT,
    createdAt: Instant = Instant.parse("2025-01-01T00:00:00Z"),
): User = User(
    role = role,
    status = status,
    name = name,
    telegramClientChatId = telegramClientChatId,
    telegramMasterChatId = telegramMasterChatId,
    accountContext = accountContext,
    createdAt = createdAt,
).apply {
    // Set the id via reflection since it's val with @GeneratedValue
    val idField = User::class.java.getDeclaredField("id")
    idField.isAccessible = true
    idField.set(this, id)
}
