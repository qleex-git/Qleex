package com.qleex.notifications.campaigns

import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Instant

/**
 * PR-§11.5 B2 — Jackson roundtrip + defaults on [AudienceSpec].
 *
 * `audience_filter` is stored as a JSONB string on the campaign entity
 * (B1 contract). This test pins the wire shape: what an admin POSTs in
 * the create/update request body MUST deserialize identically to what
 * the worker reads at /preview and /schedule time.
 */
class AudienceSpecTest {

    private val mapper = JsonMapper.builder().build()

    @Test
    fun `empty object deserializes to all-null defaults`() {
        val spec = mapper.readValue("{}", AudienceSpec::class.java)
        assertNull(spec.roles)
        assertNull(spec.hasBookings)
        assertNull(spec.lastBookingAfter)
        assertNull(spec.totalBookingsMin)
        assertNull(spec.registeredAfter)
    }

    @Test
    fun `effectiveRoles defaults to CLIENT+MASTER when roles is null`() {
        assertEquals(listOf(Role.CLIENT, Role.MASTER), AudienceSpec.EMPTY.effectiveRoles())
    }

    @Test
    fun `effectiveRoles defaults to CLIENT+MASTER when roles is empty list`() {
        assertEquals(listOf(Role.CLIENT, Role.MASTER), AudienceSpec(roles = emptyList()).effectiveRoles())
    }

    @Test
    fun `effectiveRoles honours explicit non-empty list`() {
        assertEquals(listOf(Role.CLIENT), AudienceSpec(roles = listOf(Role.CLIENT)).effectiveRoles())
    }

    @Test
    fun `full spec roundtrips through Jackson without loss`() {
        val original = AudienceSpec(
            roles = listOf(Role.CLIENT),
            hasBookings = true,
            lastBookingAfter = Instant.parse("2026-01-01T00:00:00Z"),
            totalBookingsMin = 3,
            registeredAfter = Instant.parse("2025-06-01T00:00:00Z"),
        )
        val json = mapper.writeValueAsString(original)
        val back = mapper.readValue(json, AudienceSpec::class.java)
        assertEquals(original, back)
    }

    @Test
    fun `unknown field is ignored by default - matches Jackson 3 default`() {
        // Jackson 3 default is FAIL_ON_UNKNOWN_PROPERTIES=true at the
        // mapper level for some builds but Kotlin's data-class deserializer
        // may pass-through. The contract here: if FAIL_ON_UNKNOWN is set
        // upstream by the application ObjectMapper, an unknown field will
        // throw; this unit test uses a fresh JsonMapper which defaults
        // tolerant. Service-level `parseAudienceSpec` test pins the
        // strict behaviour separately.
        val json = """{"roles":["CLIENT"],"unknownField":"foo"}"""
        val spec = mapper.readValue(json, AudienceSpec::class.java)
        assertEquals(listOf(Role.CLIENT), spec.roles)
    }

    @Test
    fun `numeric-as-string rejected for totalBookingsMin`() {
        assertThrows(Exception::class.java) {
            mapper.readValue("""{"totalBookingsMin":"three"}""", AudienceSpec::class.java)
        }
    }

    @Test
    fun `userIds list roundtrips through Jackson`() {
        val ids = listOf(
            java.util.UUID.fromString("11111111-1111-1111-1111-111111111111"),
            java.util.UUID.fromString("22222222-2222-2222-2222-222222222222"),
        )
        val original = AudienceSpec(userIds = ids)
        val back = mapper.readValue(mapper.writeValueAsString(original), AudienceSpec::class.java)
        assertEquals(ids, back.userIds)
    }

    @Test
    fun `invalid Role enum value rejected`() {
        assertThrows(Exception::class.java) {
            mapper.readValue("""{"roles":["NOT_A_ROLE"]}""", AudienceSpec::class.java)
        }
    }
}
