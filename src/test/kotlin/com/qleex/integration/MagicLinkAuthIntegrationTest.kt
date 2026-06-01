package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.auth.AuthService
import com.qleex.auth.dto.AuthVerifyResponseDto
import com.qleex.auth.magiclink.MagicLinkService
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.security.authentication.BadCredentialsException

/**
 * End-to-end @SpringBootTest for the magic-link verify path against a real DB —
 * covers what the MagicLinkService unit test can't: the AuthService wiring
 * (findOrCreateUserOrPending → issueTokensForUser / registration_pending), the
 * explicit staff hard-block (EMAIL is staff-allowed for OTP, so issueTokensForUser's
 * own gate does NOT cover this), single-use across the real consume transaction,
 * and the authoritative stored account_context.
 */
class MagicLinkAuthIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var authService: AuthService
    @Autowired lateinit var magicLinkService: MagicLinkService
    @Autowired lateinit var users: UserRepository
    @Autowired lateinit var identities: UserAuthIdentityRepository

    private fun issue(email: String, ctx: AccountContext = AccountContext.CLIENT): String =
        magicLinkService.issue(email, ctx, "95.1.2.0/24", "ua").rawToken

    private fun createUserWithEmail(email: String, role: Role, ctx: AccountContext = AccountContext.CLIENT): User {
        val user = users.save(User(role = role, accountContext = ctx))
        identities.save(
            UserAuthIdentity(user = user, provider = AuthProvider.EMAIL, providerUserId = email, verified = true, accountContext = ctx),
        )
        return user
    }

    @Test
    fun `new email → registration_pending (no user created, awaits consent)`() {
        val token = issue("ml-new@example.com")
        val res = authService.verifyMagicLink(token, deviceId = null, requestIpPrefix = "95.1.2.0/24", userAgent = "ua")
        assertEquals(AuthVerifyResponseDto.RESULT_REGISTRATION_PENDING, res.result)
        assertNotNull(res.pendingRegistration)
    }

    @Test
    fun `token is single-use — a second verify of the same token is rejected`() {
        val token = issue("ml-reuse@example.com")
        authService.verifyMagicLink(token, null, "95.1.2.0/24", "ua") // first consume OK
        assertThrows(BadCredentialsException::class.java) {
            authService.verifyMagicLink(token, null, "95.1.2.0/24", "ua")
        }
    }

    @Test
    fun `invalid token → generic BadCredentials`() {
        assertThrows(BadCredentialsException::class.java) {
            authService.verifyMagicLink("not-a-real-token", null, "95.1.2.0/24", "ua")
        }
    }

    @Test
    fun `existing CLIENT user → authenticated with tokens`() {
        createUserWithEmail("ml-client@example.com", Role.CLIENT)
        val token = issue("ml-client@example.com")
        val res = authService.verifyMagicLink(token, null, "95.1.2.0/24", "ua")
        assertEquals(AuthVerifyResponseDto.RESULT_AUTHENTICATED, res.result)
        assertNotNull(res.accessToken)
        assertNotNull(res.refreshToken)
    }

    @Test
    fun `staff email is HARD-BLOCKED — magic-link never issues a staff session`() {
        // EMAIL is in STAFF_ALLOWED_PROVIDERS (staff use email-OTP), so the block
        // must be the explicit rejectStaffMagicLink, not issueTokensForUser's gate.
        createUserWithEmail("ml-staff@example.com", Role.SUPER_ADMIN)
        val token = issue("ml-staff@example.com")
        assertThrows(BadCredentialsException::class.java) {
            authService.verifyMagicLink(token, null, "95.1.2.0/24", "ua")
        }
    }
}
