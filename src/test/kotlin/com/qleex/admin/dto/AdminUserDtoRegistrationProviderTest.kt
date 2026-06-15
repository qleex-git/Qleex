package com.qleex.admin.dto

import com.qleex.testUser
import com.qleex.users.entity.User
import com.qleex.users.enums.AuthProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** AdminUserDto surfaces the V24 registration-channel attribution to admins. */
class AdminUserDtoRegistrationProviderTest {

    private fun userWithProvider(provider: AuthProvider?): User =
        testUser().apply {
            val f = User::class.java.getDeclaredField("registrationProvider")
            f.isAccessible = true
            f.set(this, provider)
        }

    @Test
    fun `from maps registrationProvider name`() {
        val dto = AdminUserDto.from(userWithProvider(AuthProvider.GOOGLE), identities = emptyList())
        assertEquals("GOOGLE", dto.registrationProvider)
    }

    @Test
    fun `from maps null registrationProvider for legacy rows`() {
        val dto = AdminUserDto.from(userWithProvider(null), identities = emptyList())
        assertNull(dto.registrationProvider)
    }
}
