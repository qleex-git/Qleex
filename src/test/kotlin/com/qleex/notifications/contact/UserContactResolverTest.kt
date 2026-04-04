package com.qleex.notifications.contact

import com.qleex.auth.AccountContext
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.InjectMocks
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.whenever
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class UserContactResolverTest {

    @Mock lateinit var identityRepository: UserAuthIdentityRepository

    @InjectMocks lateinit var resolver: UserContactResolver

    private val userId = UUID.randomUUID()
    private val user = User(role = Role.CLIENT).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true
        f.set(this, userId)
    }

    @Test
    fun `returns email for verified EMAIL identity, normalized lowercase`() {
        val identity = UserAuthIdentity(
            user = user,
            provider = AuthProvider.EMAIL,
            providerUserId = " User@Example.COM ",
            verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(identity))

        val contacts = resolver.resolveVerifiedContacts(userId)

        assertEquals("user@example.com", contacts.email)
    }

    @Test
    fun `returns null email for unverified EMAIL identity`() {
        val identity = UserAuthIdentity(
            user = user,
            provider = AuthProvider.EMAIL,
            providerUserId = "user@example.com",
            verified = false,
            accountContext = AccountContext.CLIENT,
        )
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(identity))

        val contacts = resolver.resolveVerifiedContacts(userId)

        assertNull(contacts.email)
    }

    @Test
    fun `returns phone for verified PHONE identity`() {
        val identity = UserAuthIdentity(
            user = user,
            provider = AuthProvider.PHONE,
            providerUserId = "+79991234567",
            verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(identity))

        val contacts = resolver.resolveVerifiedContacts(userId)

        assertEquals("+79991234567", contacts.phone)
    }

    @Test
    fun `returns null for both when no identities`() {
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(emptyList())

        val contacts = resolver.resolveVerifiedContacts(userId)

        assertNull(contacts.email)
        assertNull(contacts.phone)
    }

    @Test
    fun `multiple EMAIL identities — returns first verified`() {
        val unverified = UserAuthIdentity(
            user = user,
            provider = AuthProvider.EMAIL,
            providerUserId = "first@example.com",
            verified = false,
            accountContext = AccountContext.CLIENT,
        )
        val verified = UserAuthIdentity(
            user = user,
            provider = AuthProvider.EMAIL,
            providerUserId = "second@example.com",
            verified = true,
            accountContext = AccountContext.CLIENT,
        )
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(unverified, verified))

        val contacts = resolver.resolveVerifiedContacts(userId)

        assertEquals("second@example.com", contacts.email)
    }

    @Test
    fun `returns null when identity exists but unverified`() {
        val emailIdentity = UserAuthIdentity(
            user = user,
            provider = AuthProvider.EMAIL,
            providerUserId = "user@example.com",
            verified = false,
            accountContext = AccountContext.CLIENT,
        )
        val phoneIdentity = UserAuthIdentity(
            user = user,
            provider = AuthProvider.PHONE,
            providerUserId = "+79991234567",
            verified = false,
            accountContext = AccountContext.CLIENT,
        )
        whenever(identityRepository.findAllByUserId(userId)).thenReturn(listOf(emailIdentity, phoneIdentity))

        val contacts = resolver.resolveVerifiedContacts(userId)

        assertNull(contacts.email)
        assertNull(contacts.phone)
    }
}
