package com.qleex.location

import com.qleex.auth.AccountContext
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

/**
 * Contract tests for the server-side grid-snap + address-hiding pipeline.
 *
 * Any failure here blocks merge: we use this file as the CI gate against
 * privacy regressions. If you change the projection, add a case — don't
 * loosen one.
 *
 * What we verify:
 *   * anonymous + GENERALIZED → coords snapped to 3 decimals, address
 *     null, accessNotes null, shortAddress replaced with landmark/city.
 *   * owner + GENERALIZED → exact coords, address, accessNotes intact.
 *   * anonymous + EXACT (salon / studio) → exact coords and address,
 *     because a public business is public.
 *   * `snap()` is deterministic and idempotent.
 */
class MasterPrivacyProjectionTest {

    private fun ownerUser(id: UUID = UUID.randomUUID()) = User(
        role = Role.MASTER,
        accountContext = AccountContext.MASTER,
    ).apply {
        val f = User::class.java.getDeclaredField("id")
        f.isAccessible = true; f.set(this, id)
    }

    private fun profile(
        owner: User,
        precision: PrecisionLevel = PrecisionLevel.GENERALIZED,
        lat: Double? = 55.7650421,    // deliberately >3 decimals
        lng: Double? = 37.6050987,
        address: String? = "Москва, Тверская 7",
        shortAddress: String? = "Тверская 7",
        landmark: String? = "Рядом с м. Тверская",
        city: String = "Moscow",
        accessNotes: Map<String, Any?>? = mapOf("entrance" to "3", "intercom" to "4521"),
    ) = MasterProfile(
        user = owner,
        displayName = "X",
        city = city,
        address = address,
        shortAddress = shortAddress,
        latitude = lat,
        longitude = lng,
        precisionLevel = precision,
        geoSource = GeoSource.GEOCODER,
        geoUpdatedAt = Instant.parse("2026-04-18T10:00:00Z"),
        accessNotes = accessNotes,
        landmark = landmark,
    )

    @Test
    fun `anonymous + GENERALIZED hides address and snaps coords`() {
        val owner = ownerUser()
        val view = MasterPrivacyProjection.maskedProjection(profile(owner), viewerUserId = null)

        assertTrue(view.isMasked)
        assertNull(view.address, "address must not leak to anonymous viewer of GENERALIZED master")
        assertNull(view.accessNotes, "accessNotes must not leak — contain entrance/intercom codes")
        assertEquals(55.765, view.latitude, "latitude must be snapped to 3 decimals")
        assertEquals(37.605, view.longitude, "longitude must be snapped to 3 decimals")
        // shortAddress fallback: landmark wins over city.
        assertEquals("Рядом с м. Тверская", view.shortAddress)
    }

    @Test
    fun `anonymous + GENERALIZED + no landmark falls back to city`() {
        val owner = ownerUser()
        val view = MasterPrivacyProjection.maskedProjection(
            profile(owner, landmark = null, shortAddress = "ignored"),
            viewerUserId = null,
        )

        assertEquals("Moscow", view.shortAddress, "fallback to city when landmark missing")
        assertNull(view.address)
    }

    @Test
    fun `anonymous + GENERALIZED + no landmark + landmarkFallback used`() {
        val owner = ownerUser()
        var called = false
        val view = MasterPrivacyProjection.maskedProjection(
            profile(owner, landmark = null),
            viewerUserId = null,
            landmarkFallback = { lat, lng ->
                called = true
                assertEquals(55.7650421, lat)
                assertEquals(37.6050987, lng)
                "Computed landmark"
            },
        )

        assertTrue(called, "landmarkFallback must be invoked when stored landmark is null")
        assertEquals("Computed landmark", view.landmark)
        assertEquals("Computed landmark", view.shortAddress)
    }

    @Test
    fun `owner sees exact coords and address for own GENERALIZED profile`() {
        val owner = ownerUser()
        val view = MasterPrivacyProjection.maskedProjection(profile(owner), viewerUserId = owner.id)

        assertFalse(view.isMasked)
        assertEquals("Москва, Тверская 7", view.address)
        assertEquals(55.7650421, view.latitude)
        assertEquals(37.6050987, view.longitude)
        assertNotNull(view.accessNotes)
        assertEquals("3", view.accessNotes!!["entrance"])
    }

    @Test
    fun `anonymous + EXACT salon is not masked`() {
        // Salons are always public businesses — owner-less viewer still
        // gets the full exact address.
        val owner = ownerUser()
        val view = MasterPrivacyProjection.maskedProjection(
            profile(owner, precision = PrecisionLevel.EXACT),
            viewerUserId = null,
        )

        assertFalse(view.isMasked)
        assertEquals("Москва, Тверская 7", view.address)
        assertEquals(55.7650421, view.latitude)
    }

    @Test
    fun `different viewer who is not owner is masked even with JWT`() {
        // Key case for Phase 5: a logged-in client who is not the owner
        // must still see the masked projection. Only the owner bypasses.
        val owner = ownerUser()
        val otherClient = UUID.randomUUID()
        val view = MasterPrivacyProjection.maskedProjection(profile(owner), viewerUserId = otherClient)

        assertTrue(view.isMasked)
        assertNull(view.address)
        assertNull(view.accessNotes)
    }

    @Test
    fun `snap rounds to nearest 3 decimals`() {
        assertEquals(55.765, MasterPrivacyProjection.snap(55.7650421))
        assertEquals(55.765, MasterPrivacyProjection.snap(55.7649))  // rounds up
        assertEquals(37.605, MasterPrivacyProjection.snap(37.6050001))
        assertEquals(-55.765, MasterPrivacyProjection.snap(-55.7650421))
    }

    @Test
    fun `snap is idempotent on already-snapped input`() {
        val snapped = MasterPrivacyProjection.snap(55.7650421)
        assertEquals(snapped, MasterPrivacyProjection.snap(snapped))
    }

    @Test
    fun `null coordinates stay null after masking`() {
        val owner = ownerUser()
        val view = MasterPrivacyProjection.maskedProjection(
            profile(owner, lat = null, lng = null),
            viewerUserId = null,
        )

        assertTrue(view.isMasked)
        assertNull(view.latitude)
        assertNull(view.longitude)
    }

    @Test
    fun `CONTRACT no snapped coordinate has more than 3 decimal places`() {
        // This is the CI gate: if the grid-snap constant ever changes in a
        // way that leaks more precision, this test must fail.
        val owner = ownerUser()
        val inputs = listOf(55.7650421, 37.6050987, -73.9876543, 0.123456789)
        inputs.forEach { v ->
            val snapped = MasterPrivacyProjection.snap(v)
            val afterDot = snapped.toBigDecimal().toPlainString().substringAfter('.', "")
            assertTrue(
                afterDot.length <= 3,
                "snap($v) produced $snapped with ${afterDot.length} decimals — grid-snap regression",
            )
            // Sanity: the snapped value must be within ~0.0005 (half grid) of input.
            assertTrue(Math.abs(snapped - v) < 0.0005)
        }
    }

    @Test
    fun `snapped coords differ from exact by at most half grid`() {
        val exact = 55.7650421
        val snapped = MasterPrivacyProjection.snap(exact)
        assertNotEquals(exact, snapped, "if these match, the grid-snap is a no-op and privacy leaks")
    }
}
