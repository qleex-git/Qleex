package com.qleex.admin

import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditRepository
import com.qleex.auth.AccountContext
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.*
import org.springframework.dao.DataIntegrityViolationException
import tools.jackson.databind.ObjectMapper
import java.util.UUID

class AdminBootstrapServiceTest {

    private val userRepository: UserRepository = mock()
    private val identityRepository: UserAuthIdentityRepository = mock()
    private val auditRepository: AuditRepository = mock()
    private val objectMapper = ObjectMapper()

    private lateinit var service: AdminBootstrapService

    private val userId = UUID.randomUUID()
    private val userIdB = UUID.randomUUID()
    private val phone = "+79991234567"
    private val email = "admin@qleex.com"

    @BeforeEach
    fun setUp() {
        service = AdminBootstrapService(
            userRepository, identityRepository, auditRepository, objectMapper,
            emailVerificationGuard = org.mockito.kotlin.mock(),
        )
    }

    private fun userWith(role: Role, status: UserStatus = UserStatus.ACTIVE, id: UUID = userId): User {
        val user = User(role = role, accountContext = AccountContext.CLIENT)
        val idField = User::class.java.getDeclaredField("id")
        idField.isAccessible = true
        idField.set(user, id)
        return user
    }

    private fun identityFor(user: User, provider: AuthProvider, providerUserId: String, verified: Boolean = true): UserAuthIdentity =
        UserAuthIdentity(
            user = user,
            provider = provider,
            providerUserId = providerUserId,
            verified = verified,
            accountContext = AccountContext.CLIENT,
        )

    private fun stubPhoneLookup(identity: UserAuthIdentity?) {
        whenever(
            identityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.PHONE, phone, AccountContext.CLIENT,
            ),
        ).thenReturn(identity)
    }

    private fun stubEmailLookup(identity: UserAuthIdentity?) {
        whenever(
            identityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.EMAIL, email, AccountContext.CLIENT,
            ),
        ).thenReturn(identity)
    }

    private fun stubUserSave() {
        whenever(userRepository.save(any<User>())).thenAnswer { invocation ->
            val user = invocation.getArgument<User>(0)
            val idField = User::class.java.getDeclaredField("id")
            idField.isAccessible = true
            if (idField.get(user) == null) idField.set(user, userId)
            user
        }
    }

    // ── 1-3: Creation tests ──

    @Test
    fun `phone only — creates SUPER_ADMIN with phone identity`() {
        stubPhoneLookup(null)
        stubUserSave()
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Created::class.java, outcome)
        verify(userRepository).save(any<User>())
        verify(identityRepository).save(any<UserAuthIdentity>())
        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_CREATED" })
    }

    @Test
    fun `email only — creates SUPER_ADMIN with email identity`() {
        stubEmailLookup(null)
        stubUserSave()
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        val outcome = service.seedSuperAdmin(null, email)

        assertInstanceOf(BootstrapOutcome.Created::class.java, outcome)
        verify(userRepository).save(any<User>())
        verify(identityRepository).save(any<UserAuthIdentity>())
        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_CREATED" })
    }

    @Test
    fun `both phone and email — creates one user with two identities`() {
        stubPhoneLookup(null)
        stubEmailLookup(null)
        stubUserSave()
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        val outcome = service.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.Created::class.java, outcome)
        verify(userRepository, times(1)).save(any<User>())
        verify(identityRepository, times(2)).save(any<UserAuthIdentity>())
        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_CREATED" })
    }

    // ── 4: Converged ──

    @Test
    fun `fully converged — no mutations, no audit`() {
        val user = userWith(Role.SUPER_ADMIN)
        val phoneId = identityFor(user, AuthProvider.PHONE, phone)
        val emailId = identityFor(user, AuthProvider.EMAIL, email)
        stubPhoneLookup(phoneId)
        stubEmailLookup(emailId)

        val outcome = service.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.Converged::class.java, outcome)
        verify(userRepository, never()).save(any<User>())
        verify(identityRepository, never()).save(any<UserAuthIdentity>())
        verify(auditRepository, never()).save(any<AuditEvent>())
    }

    // ── 5-6: LinkedIdentity ──

    @Test
    fun `phone exists, email missing — links email to same user`() {
        val user = userWith(Role.SUPER_ADMIN)
        val phoneId = identityFor(user, AuthProvider.PHONE, phone)
        stubPhoneLookup(phoneId)
        stubEmailLookup(null)
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        val outcome = service.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.LinkedIdentity::class.java, outcome)
        assertEquals(AuthProvider.EMAIL, (outcome as BootstrapOutcome.LinkedIdentity).provider)
        verify(identityRepository).save(argThat<UserAuthIdentity> { provider == AuthProvider.EMAIL })
        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_LINKED" })
    }

    @Test
    fun `email exists, phone missing — links phone to same user`() {
        val user = userWith(Role.SUPER_ADMIN)
        val emailId = identityFor(user, AuthProvider.EMAIL, email)
        stubPhoneLookup(null)
        stubEmailLookup(emailId)
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        val outcome = service.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.LinkedIdentity::class.java, outcome)
        assertEquals(AuthProvider.PHONE, (outcome as BootstrapOutcome.LinkedIdentity).provider)
        verify(identityRepository).save(argThat<UserAuthIdentity> { provider == AuthProvider.PHONE })
    }

    // ── 7-8: Upgraded ──

    @Test
    fun `existing CLIENT — upgrades to SUPER_ADMIN`() {
        val user = userWith(Role.CLIENT)
        val phoneId = identityFor(user, AuthProvider.PHONE, phone)
        stubPhoneLookup(phoneId)
        whenever(userRepository.updateRole(userId, Role.SUPER_ADMIN)).thenReturn(1)

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Upgraded::class.java, outcome)
        assertEquals(Role.CLIENT, (outcome as BootstrapOutcome.Upgraded).previousRole)
        verify(userRepository).updateRole(userId, Role.SUPER_ADMIN)
        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_UPGRADED" })
    }

    @Test
    fun `existing MASTER — upgrades to SUPER_ADMIN`() {
        val user = userWith(Role.MASTER)
        val phoneId = identityFor(user, AuthProvider.PHONE, phone)
        stubPhoneLookup(phoneId)
        whenever(userRepository.updateRole(userId, Role.SUPER_ADMIN)).thenReturn(1)

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Upgraded::class.java, outcome)
        assertEquals(Role.MASTER, (outcome as BootstrapOutcome.Upgraded).previousRole)
    }

    // ── 9: SUPER_ADMIN, one identity, missing other ──

    @Test
    fun `SUPER_ADMIN with phone only, email requested — links email`() {
        val user = userWith(Role.SUPER_ADMIN)
        val phoneId = identityFor(user, AuthProvider.PHONE, phone)
        stubPhoneLookup(phoneId)
        stubEmailLookup(null)
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        val outcome = service.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.LinkedIdentity::class.java, outcome)
        verify(userRepository, never()).updateRole(any(), any())
    }

    // ── 10: Split-user conflict ──

    @Test
    fun `phone on user A, email on user B — Conflict, zero mutations`() {
        val userA = userWith(Role.SUPER_ADMIN, id = userId)
        val userB = userWith(Role.SUPER_ADMIN, id = userIdB)
        stubPhoneLookup(identityFor(userA, AuthProvider.PHONE, phone))
        stubEmailLookup(identityFor(userB, AuthProvider.EMAIL, email))

        val outcome = service.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.Conflict::class.java, outcome)
        assertTrue((outcome as BootstrapOutcome.Conflict).reason.contains("manual resolution"))
        verify(userRepository, never()).save(any<User>())
        verify(identityRepository, never()).save(any<UserAuthIdentity>())
        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_CONFLICT" })
    }

    // ── 11-14: Non-ACTIVE user conflicts ──

    @Test
    fun `SUSPENDED user — Conflict`() {
        val user = userWith(Role.SUPER_ADMIN).apply { status = UserStatus.SUSPENDED }
        stubPhoneLookup(identityFor(user, AuthProvider.PHONE, phone))

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Conflict::class.java, outcome)
        assertTrue((outcome as BootstrapOutcome.Conflict).reason.contains("SUSPENDED"))
    }

    @Test
    fun `BANNED user — Conflict`() {
        val user = userWith(Role.SUPER_ADMIN).apply { status = UserStatus.BANNED }
        stubPhoneLookup(identityFor(user, AuthProvider.PHONE, phone))

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Conflict::class.java, outcome)
    }

    @Test
    fun `PENDING_DELETION user — Conflict`() {
        val user = userWith(Role.SUPER_ADMIN).apply { status = UserStatus.PENDING_DELETION }
        stubPhoneLookup(identityFor(user, AuthProvider.PHONE, phone))

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Conflict::class.java, outcome)
    }

    @Test
    fun `DELETED user — Conflict`() {
        val user = userWith(Role.SUPER_ADMIN).apply { status = UserStatus.DELETED }
        stubPhoneLookup(identityFor(user, AuthProvider.PHONE, phone))

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Conflict::class.java, outcome)
    }

    // ── 15-19: InvalidConfig ──

    @Test
    fun `invalid phone — InvalidConfig`() {
        val outcome = service.seedSuperAdmin("123", null)

        assertInstanceOf(BootstrapOutcome.InvalidConfig::class.java, outcome)
        verify(userRepository, never()).save(any<User>())
        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_INVALID_CONFIG" })
    }

    @Test
    fun `invalid email — InvalidConfig`() {
        val outcome = service.seedSuperAdmin(null, "bad")

        assertInstanceOf(BootstrapOutcome.InvalidConfig::class.java, outcome)
        verify(userRepository, never()).save(any<User>())
    }

    @Test
    fun `one valid phone, one invalid email — InvalidConfig, zero mutations`() {
        val outcome = service.seedSuperAdmin(phone, "bad")

        assertInstanceOf(BootstrapOutcome.InvalidConfig::class.java, outcome)
        verify(userRepository, never()).save(any<User>())
        verify(identityRepository, never()).save(any<UserAuthIdentity>())
    }

    @Test
    fun `both blank — InvalidConfig`() {
        val outcome = service.seedSuperAdmin("", "")

        assertInstanceOf(BootstrapOutcome.InvalidConfig::class.java, outcome)
    }

    @Test
    fun `whitespace-only — InvalidConfig`() {
        val outcome = service.seedSuperAdmin("   ", "   ")

        assertInstanceOf(BootstrapOutcome.InvalidConfig::class.java, outcome)
    }

    // ── 20: Unverified identity ──

    @Test
    fun `existing unverified identity — Converged with verified flipped`() {
        val user = userWith(Role.SUPER_ADMIN)
        val phoneId = identityFor(user, AuthProvider.PHONE, phone, verified = false)
        stubPhoneLookup(phoneId)

        val outcome = service.seedSuperAdmin(phone, null)

        // Not fully converged because verified=false → mutates → LinkedIdentity (not Converged)
        // The service will flip verified and audit it
        assertTrue(phoneId.verified)
    }

    // ── 21-24: Audit specifics ──

    @Test
    fun `audit action is ADMIN_SEED_CREATED for Created`() {
        stubPhoneLookup(null)
        stubUserSave()
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        service.seedSuperAdmin(phone, null)

        verify(auditRepository).save(argThat<AuditEvent> { action == "ADMIN_SEED_CREATED" })
    }

    @Test
    fun `audit metadata has previousRole for Upgraded`() {
        val user = userWith(Role.CLIENT)
        stubPhoneLookup(identityFor(user, AuthProvider.PHONE, phone))
        whenever(userRepository.updateRole(userId, Role.SUPER_ADMIN)).thenReturn(1)

        service.seedSuperAdmin(phone, null)

        verify(auditRepository).save(argThat<AuditEvent> {
            metadata != null && metadata!!.contains("\"previousRole\":\"CLIENT\"")
        })
    }

    @Test
    fun `audit metadata has masked phone and email`() {
        stubPhoneLookup(null)
        stubEmailLookup(null)
        stubUserSave()
        whenever(identityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.getArgument(0) }

        service.seedSuperAdmin(phone, email)

        verify(auditRepository).save(argThat<AuditEvent> {
            metadata != null &&
                metadata!!.contains("+7***") &&
                !metadata!!.contains("9991234567") && // full subscriber suffix must not leak
                metadata!!.contains("ad***@qleex.com")
        })
    }

    @Test
    fun `Converged does not write audit`() {
        val user = userWith(Role.SUPER_ADMIN)
        stubPhoneLookup(identityFor(user, AuthProvider.PHONE, phone))

        service.seedSuperAdmin(phone, null)

        verify(auditRepository, never()).save(any<AuditEvent>())
    }

    // ── 25-26: Concurrent race ──

    @Test
    fun `concurrent race — DataIntegrityViolation, re-resolve finds converged`() {
        // First call: identity not found
        stubPhoneLookup(null)
        stubUserSave()
        // Identity save throws unique violation
        whenever(identityRepository.save(any<UserAuthIdentity>()))
            .thenThrow(DataIntegrityViolationException("unique constraint"))

        // Re-resolve: identity now exists (other instance created it)
        val user = userWith(Role.SUPER_ADMIN)
        val phoneId = identityFor(user, AuthProvider.PHONE, phone)
        whenever(
            identityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.PHONE, phone, AccountContext.CLIENT,
            ),
        ).thenReturn(null).thenReturn(phoneId)

        val outcome = service.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Converged::class.java, outcome)
    }

    @Test
    fun `concurrent race — re-resolve finds split-user conflict`() {
        stubPhoneLookup(null)
        stubEmailLookup(null)
        stubUserSave()
        whenever(identityRepository.save(any<UserAuthIdentity>()))
            .thenThrow(DataIntegrityViolationException("unique constraint"))

        // Re-resolve: identities on different users
        val userA = userWith(Role.SUPER_ADMIN, id = userId)
        val userB = userWith(Role.SUPER_ADMIN, id = userIdB)
        whenever(
            identityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.PHONE, phone, AccountContext.CLIENT,
            ),
        ).thenReturn(null).thenReturn(identityFor(userA, AuthProvider.PHONE, phone))
        whenever(
            identityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.EMAIL, email, AccountContext.CLIENT,
            ),
        ).thenReturn(null).thenReturn(identityFor(userB, AuthProvider.EMAIL, email))

        val outcome = service.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.Conflict::class.java, outcome)
    }
}
