package com.qleex.fixtures

import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

class FixtureContractTest {

    @Test
    fun `default masterProfile has non-null ID and isActive true`() {
        val profile = MasterTestFixtures.masterProfile()
        assertEquals(MasterTestFixtures.DEFAULT_MASTER_ID, profile.id)
        assertTrue(profile.isActive)
    }

    @Test
    fun `default masterService linked to its master`() {
        val master = MasterTestFixtures.masterProfile()
        val service = MasterTestFixtures.masterService(master)
        assertEquals(master.id, service.master.id)
    }

    @Test
    fun `default booking has coherent graph - client is not master user`() {
        val booking = BookingTestFixtures.booking()
        assertNotEquals(booking.client.id, booking.master.user.id)
        assertEquals(BookingTestFixtures.DEFAULT_BOOKING_ID, booking.id)
    }

    @Test
    fun `default payment linked to its booking`() {
        val booking = BookingTestFixtures.booking()
        val payment = PaymentTestFixtures.payment(booking = booking)
        assertEquals(booking.id, payment.booking.id)
        assertEquals(PaymentTestFixtures.DEFAULT_PAYMENT_ID, payment.id)
    }

    @Test
    fun `setId works on User`() {
        val id = UUID.randomUUID()
        val user = testUser()
        TestIdHelper.setId(user, id)
        assertEquals(id, user.id)
    }

    @Test
    fun `setId works on MasterProfile`() {
        val id = UUID.randomUUID()
        val profile = MasterTestFixtures.masterProfile()
        TestIdHelper.setId(profile, id)
        assertEquals(id, profile.id)
    }

    @Test
    fun `setId works on Booking`() {
        val id = UUID.randomUUID()
        val booking = BookingTestFixtures.booking()
        TestIdHelper.setId(booking, id)
        assertEquals(id, booking.id)
    }

    @Test
    fun `setId works on Payment`() {
        val id = UUID.randomUUID()
        val payment = PaymentTestFixtures.payment()
        TestIdHelper.setId(payment, id)
        assertEquals(id, payment.id)
    }

    @Test
    fun `setId throws on class without id field`() {
        val obj = object {}
        assertThrows(IllegalArgumentException::class.java) {
            TestIdHelper.setId(obj, UUID.randomUUID())
        }
    }
}
