package com.qleex.admin

import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.boot.DefaultApplicationArguments
import java.util.UUID

class AdminSeederTest {

    private val bootstrapService: AdminBootstrapService = mock()
    private val args = DefaultApplicationArguments()

    @Test
    fun `enabled=false — zero interactions with service`() {
        val props = AdminSeedProperties(enabled = false)
        val seeder = AdminSeeder(props, bootstrapService)

        seeder.run(args)

        verify(bootstrapService, never()).seedSuperAdmin(org.mockito.kotlin.any(), org.mockito.kotlin.any())
    }

    @Test
    fun `Conflict outcome — throws IllegalStateException`() {
        val props = AdminSeedProperties(enabled = true, phone = "+79991234567")
        val seeder = AdminSeeder(props, bootstrapService)
        whenever(bootstrapService.seedSuperAdmin("+79991234567", null))
            .thenReturn(BootstrapOutcome.Conflict("split-user"))

        assertThrows<IllegalStateException> { seeder.run(args) }
    }

    @Test
    fun `InvalidConfig outcome — throws IllegalStateException`() {
        val props = AdminSeedProperties(enabled = true, phone = "+79991234567")
        val seeder = AdminSeeder(props, bootstrapService)
        whenever(bootstrapService.seedSuperAdmin("+79991234567", null))
            .thenReturn(BootstrapOutcome.InvalidConfig("bad format"))

        assertThrows<IllegalStateException> { seeder.run(args) }
    }

    @Test
    fun `Created outcome — no exception`() {
        val props = AdminSeedProperties(enabled = true, phone = "+79991234567")
        val seeder = AdminSeeder(props, bootstrapService)
        whenever(bootstrapService.seedSuperAdmin("+79991234567", null))
            .thenReturn(BootstrapOutcome.Created(UUID.randomUUID()))

        assertDoesNotThrow { seeder.run(args) }
    }

    @Test
    fun `Converged outcome — no exception`() {
        val props = AdminSeedProperties(enabled = true, phone = "+79991234567")
        val seeder = AdminSeeder(props, bootstrapService)
        whenever(bootstrapService.seedSuperAdmin("+79991234567", null))
            .thenReturn(BootstrapOutcome.Converged(UUID.randomUUID()))

        assertDoesNotThrow { seeder.run(args) }
    }

    @Test
    fun `Upgraded outcome — no exception`() {
        val props = AdminSeedProperties(enabled = true, phone = "+79991234567")
        val seeder = AdminSeeder(props, bootstrapService)
        whenever(bootstrapService.seedSuperAdmin("+79991234567", null))
            .thenReturn(BootstrapOutcome.Upgraded(UUID.randomUUID(), Role.CLIENT))

        assertDoesNotThrow { seeder.run(args) }
    }

    @Test
    fun `LinkedIdentity outcome — no exception`() {
        val props = AdminSeedProperties(enabled = true, phone = "+79991234567")
        val seeder = AdminSeeder(props, bootstrapService)
        whenever(bootstrapService.seedSuperAdmin("+79991234567", null))
            .thenReturn(BootstrapOutcome.LinkedIdentity(UUID.randomUUID(), AuthProvider.EMAIL))

        assertDoesNotThrow { seeder.run(args) }
    }
}
