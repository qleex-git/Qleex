package com.qleex.admin

import com.qleex.audit.AuditRepository
import com.qleex.auth.AccountContext
import com.qleex.integration.AbstractIntegrationTest
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired

class AdminBootstrapServiceIntegrationTest : AbstractIntegrationTest() {

    @Autowired
    lateinit var bootstrapService: AdminBootstrapService

    @Autowired
    lateinit var identityRepository: UserAuthIdentityRepository

    @Autowired
    lateinit var auditRepository: AuditRepository

    private val phone = "+79991234567"
    private val email = "admin@qleex.com"

    @Test
    fun `creates user + identity + audit in single transaction`() {
        val outcome = bootstrapService.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Created::class.java, outcome)
        val userId = (outcome as BootstrapOutcome.Created).userId

        val user = userRepository.findById(userId).orElse(null)
        assertNotNull(user)
        assertEquals(Role.SUPER_ADMIN, user.role)

        val identity = identityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, phone, AccountContext.CLIENT,
        )
        assertNotNull(identity)
        assertTrue(identity!!.verified)

        val audits = auditRepository.findAll().filter { it.action == "ADMIN_SEED_CREATED" }
        assertEquals(1, audits.size)
    }

    @Test
    fun `updateRole persists and reloaded user has SUPER_ADMIN`() {
        val user = userRepository.save(User(role = Role.CLIENT, accountContext = AccountContext.CLIENT))
        identityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = AuthProvider.PHONE,
                providerUserId = phone,
                verified = true,
                accountContext = AccountContext.CLIENT,
            ),
        )

        val outcome = bootstrapService.seedSuperAdmin(phone, null)

        assertInstanceOf(BootstrapOutcome.Upgraded::class.java, outcome)
        assertEquals(Role.CLIENT, (outcome as BootstrapOutcome.Upgraded).previousRole)

        val reloaded = userRepository.findById(user.id!!).get()
        assertEquals(Role.SUPER_ADMIN, reloaded.role)
    }

    @Test
    fun `dirty checking persists verified=true`() {
        val user = userRepository.save(User(role = Role.SUPER_ADMIN, accountContext = AccountContext.CLIENT))
        identityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = AuthProvider.PHONE,
                providerUserId = phone,
                verified = false,
                accountContext = AccountContext.CLIENT,
            ),
        )

        bootstrapService.seedSuperAdmin(phone, null)

        val reloaded = identityRepository.findByProviderAndProviderUserIdAndAccountContext(
            AuthProvider.PHONE, phone, AccountContext.CLIENT,
        )
        assertNotNull(reloaded)
        assertTrue(reloaded!!.verified)
    }

    @Test
    fun `identity unique constraint prevents duplicate`() {
        val user = userRepository.save(User(role = Role.SUPER_ADMIN, accountContext = AccountContext.CLIENT))
        identityRepository.save(
            UserAuthIdentity(
                user = user,
                provider = AuthProvider.PHONE,
                providerUserId = phone,
                verified = true,
                accountContext = AccountContext.CLIENT,
            ),
        )

        // Should detect existing and return Converged, not attempt duplicate insert
        val outcome = bootstrapService.seedSuperAdmin(phone, null)
        assertInstanceOf(BootstrapOutcome.Converged::class.java, outcome)
    }

    @Test
    fun `idempotent — second call returns Converged, no new rows`() {
        val first = bootstrapService.seedSuperAdmin(phone, email)
        assertInstanceOf(BootstrapOutcome.Created::class.java, first)

        val userCountBefore = userRepository.count()
        val identityCountBefore = identityRepository.count()
        val auditCountBefore = auditRepository.count()

        val second = bootstrapService.seedSuperAdmin(phone, email)
        assertInstanceOf(BootstrapOutcome.Converged::class.java, second)

        assertEquals(userCountBefore, userRepository.count())
        assertEquals(identityCountBefore, identityRepository.count())
        // Converged does not write audit
        assertEquals(auditCountBefore, auditRepository.count())
    }

    @Test
    fun `both phone and email — creates one user with two identities`() {
        val outcome = bootstrapService.seedSuperAdmin(phone, email)

        assertInstanceOf(BootstrapOutcome.Created::class.java, outcome)
        val userId = (outcome as BootstrapOutcome.Created).userId

        val identities = identityRepository.findAllByUserId(userId)
        assertEquals(2, identities.size)
        assertTrue(identities.all { it.verified })
        assertTrue(identities.any { it.provider == AuthProvider.PHONE })
        assertTrue(identities.any { it.provider == AuthProvider.EMAIL })
    }
}
