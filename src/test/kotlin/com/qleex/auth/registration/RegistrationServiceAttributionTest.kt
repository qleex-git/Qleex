package com.qleex.auth.registration

import com.qleex.audit.AuditService
import com.qleex.auth.AccountContext
import com.qleex.common.config.AppUrlProperties
import com.qleex.consent.ConsentService
import com.qleex.legal.LegalDocumentService
import com.qleex.legal.LegalGateService
import com.qleex.legal.repository.LegalDocumentRepository
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/**
 * Registration-channel attribution (V24): [RegistrationService.findOrCreateUser]
 * stamps `registrationProvider` on brand-new users and never touches it for an
 * existing identity.
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RegistrationServiceAttributionTest {

    private val consentService: ConsentService = org.mockito.kotlin.mock()
    private val auditService: AuditService = org.mockito.kotlin.mock()
    private val objectMapper = ObjectMapper()
    private val userRepository: UserRepository = org.mockito.kotlin.mock()
    private val userAuthIdentityRepository: UserAuthIdentityRepository = org.mockito.kotlin.mock()
    private val appUrlProperties: AppUrlProperties = org.mockito.kotlin.mock()
    private val meterRegistry = SimpleMeterRegistry()
    private val clock: Clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC)
    private val legalGateService: LegalGateService = org.mockito.kotlin.mock()
    private val legalDocumentService: LegalDocumentService = org.mockito.kotlin.mock()
    private val legalDocumentRepository: LegalDocumentRepository = org.mockito.kotlin.mock()
    private val lifecycleEmailService: LifecycleEmailService = org.mockito.kotlin.mock()

    private lateinit var service: RegistrationService

    @BeforeEach
    fun setUp() {
        service = RegistrationService(
            consentService = consentService,
            auditService = auditService,
            objectMapper = objectMapper,
            userRepository = userRepository,
            userAuthIdentityRepository = userAuthIdentityRepository,
            appUrlProperties = appUrlProperties,
            meterRegistry = meterRegistry,
            clock = clock,
            legalGateService = legalGateService,
            legalDocumentService = legalDocumentService,
            legalDocumentRepository = legalDocumentRepository,
            lifecycleEmailService = lifecycleEmailService,
        )
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }
        whenever(userAuthIdentityRepository.save(any<UserAuthIdentity>())).thenAnswer { it.arguments[0] }
    }

    @ParameterizedTest
    @EnumSource(AuthProvider::class)
    fun `findOrCreateUser stamps registrationProvider on new users for every provider`(provider: AuthProvider) {
        whenever(
            userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
                provider, "id-$provider", AccountContext.CLIENT,
            ),
        ).thenReturn(null)

        val (user, isNew) = service.findOrCreateUser(provider, "id-$provider", AccountContext.CLIENT)

        assertTrue(isNew)
        assertEquals(provider, user.registrationProvider)

        // Assert the value persisted to the DB matches the saved entity.
        val captor = argumentCaptor<User>()
        verify(userRepository).save(captor.capture())
        assertEquals(provider, captor.firstValue.registrationProvider)
    }

    @Test
    fun `findOrCreateUser does NOT alter registrationProvider for an existing identity`() {
        // Existing user signed up via TELEGRAM; a later login attempt comes via EMAIL.
        val existing = testUser().apply {
            val f = User::class.java.getDeclaredField("registrationProvider")
            f.isAccessible = true
            f.set(this, AuthProvider.TELEGRAM)
        }
        val identity = UserAuthIdentity(
            user = existing,
            provider = AuthProvider.EMAIL,
            providerUserId = "a@b.com",
            verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(
            userAuthIdentityRepository.findByProviderAndProviderUserIdAndAccountContext(
                AuthProvider.EMAIL, "a@b.com", AccountContext.CLIENT,
            ),
        ).thenReturn(identity)

        val (user, isNew) = service.findOrCreateUser(AuthProvider.EMAIL, "a@b.com", AccountContext.CLIENT)

        assertFalse(isNew)
        // Unchanged — registration channel is immutable; the existing-identity path returns early.
        assertEquals(AuthProvider.TELEGRAM, user.registrationProvider)
        verify(userRepository, never()).save(any<User>())
    }

    @Test
    fun `new User defaults registrationProvider to null when constructed without it`() {
        // Sanity: the field is nullable for legacy / bare-construction paths.
        assertNull(User(role = com.qleex.users.enums.Role.CLIENT).registrationProvider)
    }
}
