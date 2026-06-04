package com.qleex.auth.staff

import com.qleex.auth.StaffAuthProperties
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.BusinessRuleException
import com.qleex.notifications.transport.LifecycleEmailService
import com.qleex.testUser
import com.qleex.users.enums.Role
import com.qleex.users.repository.RefreshTokenRepository
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.crypto.password.PasswordEncoder
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class StaffPasswordServiceTest {

    @Mock lateinit var userRepository: UserRepository
    @Mock lateinit var userAuthIdentityRepository: UserAuthIdentityRepository
    @Mock lateinit var refreshTokenRepository: RefreshTokenRepository
    @Mock lateinit var passwordEncoder: PasswordEncoder
    @Mock lateinit var lifecycleEmailService: LifecycleEmailService
    @Mock lateinit var breachedPasswordChecker: BreachedPasswordChecker

    private lateinit var service: StaffPasswordService
    private val clock: Clock = Clock.fixed(Instant.parse("2026-06-04T10:00:00Z"), ZoneId.of("UTC"))
    private val id = UUID.fromString("00000000-0000-0000-0000-0000000000a1")
    private val appUrlProperties = AppUrlProperties(
        clientBaseUrl = "https://qleex.com", masterBaseUrl = "https://master.qleex.com", adminBaseUrl = "https://admin.qleex.com",
    )

    @BeforeEach
    fun setUp() {
        service = StaffPasswordService(
            userRepository, userAuthIdentityRepository, refreshTokenRepository, passwordEncoder,
            lifecycleEmailService, appUrlProperties, StaffAuthProperties(), breachedPasswordChecker, clock,
        )
    }

    @Test
    fun `changeOwnPassword — wrong current password rejected, nothing saved`() {
        val staff = testUser(id = id, role = Role.ADMIN).apply { passwordHash = "old" }
        whenever(userRepository.findByIdForUpdate(id)).thenReturn(staff)
        whenever(passwordEncoder.matches(eq("wrong"), eq("old"))).thenReturn(false)

        assertThrows(BadCredentialsException::class.java) {
            service.changeOwnPassword(id, "wrong", "NewValidPass1!")
        }
        verify(userRepository, never()).save(any())
        verify(refreshTokenRepository, never()).deleteAllByUserId(any())
    }

    @Test
    fun `changeOwnPassword — non-staff rejected`() {
        val client = testUser(id = id, role = Role.CLIENT).apply { passwordHash = "old" }
        whenever(userRepository.findByIdForUpdate(id)).thenReturn(client)

        assertThrows(BusinessRuleException::class.java) {
            service.changeOwnPassword(id, "whatever", "NewValidPass1!")
        }
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `changeOwnPassword — weak new password rejected`() {
        val staff = testUser(id = id, role = Role.ADMIN).apply { passwordHash = "old" }
        whenever(userRepository.findByIdForUpdate(id)).thenReturn(staff)
        whenever(passwordEncoder.matches(eq("OldPass1!xx"), eq("old"))).thenReturn(true)

        assertThrows(BusinessRuleException::class.java) {
            service.changeOwnPassword(id, "OldPass1!xx", "password123!")
        }
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `changeOwnPassword — new equal to current rejected`() {
        val staff = testUser(id = id, role = Role.ADMIN).apply { passwordHash = "old" }
        whenever(userRepository.findByIdForUpdate(id)).thenReturn(staff)
        whenever(passwordEncoder.matches(eq("OldPass1!xx"), eq("old"))).thenReturn(true)
        whenever(passwordEncoder.matches(eq("NewValidPass1!"), eq("old"))).thenReturn(true)

        assertThrows(BusinessRuleException::class.java) {
            service.changeOwnPassword(id, "OldPass1!xx", "NewValidPass1!")
        }
        verify(userRepository, never()).save(any())
    }

    @Test
    fun `changeOwnPassword — happy path clears flag, re-hashes, revokes sessions`() {
        val staff = testUser(id = id, role = Role.ADMIN).apply {
            passwordHash = "old"; mustChangePassword = true
        }
        whenever(userRepository.findByIdForUpdate(id)).thenReturn(staff)
        whenever(passwordEncoder.matches(eq("OldPass1!xx"), eq("old"))).thenReturn(true)
        whenever(passwordEncoder.matches(eq("NewValidPass1!"), eq("old"))).thenReturn(false)
        whenever(passwordEncoder.encode(eq("NewValidPass1!"))).thenReturn("newhash")
        whenever(userAuthIdentityRepository.findAllByUserId(id)).thenReturn(emptyList())

        service.changeOwnPassword(id, "OldPass1!xx", "NewValidPass1!")

        assertEquals(false, staff.mustChangePassword)
        assertEquals("newhash", staff.passwordHash)
        verify(userRepository).save(staff)
        verify(refreshTokenRepository).deleteAllByUserId(id)
    }
}
