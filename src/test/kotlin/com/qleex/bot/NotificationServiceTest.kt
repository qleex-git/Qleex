package com.qleex.bot

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import com.qleex.payments.enums.PaymentMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import java.time.Instant

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationServiceTest {

    @Mock lateinit var clientBot: TelegramBotClient
    @Mock lateinit var masterBot: TelegramBotClient

    private lateinit var notificationService: NotificationService

    private fun data(
        masterChatId: Long? = 100L,
        clientChatId: Long? = 200L,
        cancelledBy: CancelledBy? = null,
        cancelReason: String? = null,
        isLateCancellation: Boolean = false,
        masterTimezone: String = "UTC",
        priceKopecks: Int = 0,
        paymentMode: PaymentMode? = null,
        depositPercent: Int? = null,
    ) = BookingNotificationData(
        masterChatId = masterChatId,
        clientChatId = clientChatId,
        masterId = java.util.UUID.randomUUID(),
        clientId = java.util.UUID.randomUUID(),
        masterDisplayName = "Master Name",
        serviceName = "Haircut",
        startsAt = Instant.parse("2025-06-02T10:00:00Z"),
        cancelledBy = cancelledBy,
        cancelReason = cancelReason,
        isLateCancellation = isLateCancellation,
        masterTimezone = masterTimezone,
        priceKopecks = priceKopecks,
        paymentMode = paymentMode,
        depositPercent = depositPercent,
    )

    @BeforeEach
    fun setUp() {
        whenever(clientBot.isConfigured).thenReturn(true)
        whenever(masterBot.isConfigured).thenReturn(true)
        notificationService = NotificationService(clientBot, masterBot)
    }

    // --- notifyMasterNewBooking ---

    @Test
    fun `notifyMasterNewBooking sends message to master via masterBot`() {
        notificationService.notifyMasterNewBooking(data())

        verify(masterBot).sendMessage(eq(100L), argThat { contains("Новая запись") })
        verify(clientBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyMasterNewBooking skips when masterChatId is null`() {
        notificationService.notifyMasterNewBooking(data(masterChatId = null))

        verify(masterBot, never()).sendMessage(any(), any())
    }

    // --- notifyClientBookingConfirmed ---

    @Test
    fun `notifyClientBookingConfirmed sends to client via clientBot`() {
        notificationService.notifyClientBookingConfirmed(data())

        verify(clientBot).sendMessage(eq(200L), argThat { contains("подтверждена") })
        verify(masterBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyClientBookingConfirmed skips when clientChatId is null`() {
        notificationService.notifyClientBookingConfirmed(data(clientChatId = null))

        verify(clientBot, never()).sendMessage(any(), any())
    }

    // --- notifyBookingCancelled ---

    @Test
    fun `notifyBookingCancelled by CLIENT sends to master via masterBot`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.CLIENT))

        verify(masterBot).sendMessage(eq(100L), argThat { contains("отменена клиентом") })
        verify(clientBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyBookingCancelled by MASTER sends to client via clientBot`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.MASTER))

        verify(clientBot).sendMessage(eq(200L), argThat { contains("отменена мастером") })
        verify(masterBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyBookingCancelled by SYSTEM sends to client via clientBot`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.SYSTEM))

        verify(clientBot).sendMessage(eq(200L), argThat { contains("отменена системой") })
    }

    @Test
    fun `notifyBookingCancelled by CLIENT includes reason`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.CLIENT, cancelReason = "Changed plans"))

        verify(masterBot).sendMessage(eq(100L), argThat { contains("Changed plans") })
    }

    @Test
    fun `notifyBookingCancelled by CLIENT skips when masterChatId is null`() {
        notificationService.notifyBookingCancelled(data(masterChatId = null, cancelledBy = CancelledBy.CLIENT))

        verify(masterBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyBookingCancelled with null cancelledBy does nothing`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = null))

        verify(clientBot, never()).sendMessage(any(), any())
        verify(masterBot, never()).sendMessage(any(), any())
    }

    // --- notifyReminder ---

    @Test
    fun `notifyReminder sends to client via clientBot and master via masterBot`() {
        notificationService.notifyReminder(data(), 24)

        verify(clientBot).sendMessage(eq(200L), argThat { contains("24 часов") })
        verify(masterBot).sendMessage(eq(100L), argThat { contains("24 часов") })
    }

    @Test
    fun `notifyReminder 1 hour uses singular form`() {
        notificationService.notifyReminder(data(), 1)

        verify(clientBot).sendMessage(eq(200L), argThat { contains("1 час") })
    }

    @Test
    fun `notifyReminder skips null chatIds`() {
        notificationService.notifyReminder(data(masterChatId = null, clientChatId = null), 24)

        verify(clientBot, never()).sendMessage(any(), any())
        verify(masterBot, never()).sendMessage(any(), any())
    }

    // --- Late cancellation label ---

    @Test
    fun `notifyBookingCancelled by CLIENT includes late label`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.CLIENT, isLateCancellation = true))

        verify(masterBot).sendMessage(eq(100L), argThat { contains("Поздняя отмена") })
    }

    // --- notifyClientBookingCompleted ---

    @Test
    fun `notifyClientBookingCompleted sends to client via clientBot`() {
        notificationService.notifyClientBookingCompleted(data())

        verify(clientBot).sendMessage(eq(200L), argThat { contains("Визит завершён") })
        verify(masterBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyClientBookingCompleted skips when clientChatId is null`() {
        notificationService.notifyClientBookingCompleted(data(clientChatId = null))

        verify(clientBot, never()).sendMessage(any(), any())
    }

    // --- notifyMasterBookingNoShow ---

    @Test
    fun `notifyMasterBookingNoShow sends to master via masterBot`() {
        notificationService.notifyMasterBookingNoShow(data())

        verify(masterBot).sendMessage(eq(100L), argThat { contains("Неявка клиента") })
        verify(clientBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyMasterBookingNoShow skips when masterChatId is null`() {
        notificationService.notifyMasterBookingNoShow(data(masterChatId = null))

        verify(masterBot, never()).sendMessage(any(), any())
    }

    // --- notifyAutoNoShow ---

    @Test
    fun `notifyAutoNoShow sends to master via masterBot`() {
        notificationService.notifyAutoNoShow(data())

        verify(masterBot).sendMessage(eq(100L), argThat { contains("Неявка клиента") })
        verify(clientBot, never()).sendMessage(any(), any())
    }

    // --- Graceful degradation ---

    @Test
    fun `unconfigured masterBot logs warn and skips`() {
        whenever(masterBot.isConfigured).thenReturn(false)
        notificationService = NotificationService(clientBot, masterBot)

        notificationService.notifyMasterNewBooking(data())

        verify(masterBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `unconfigured clientBot logs warn and skips`() {
        whenever(clientBot.isConfigured).thenReturn(false)
        notificationService = NotificationService(clientBot, masterBot)

        notificationService.notifyClientBookingConfirmed(data())

        verify(clientBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `null chatId skips without error or warn`() {
        // Should not even check isConfigured when chatId is null
        notificationService.notifyMasterNewBooking(data(masterChatId = null))
        notificationService.notifyClientBookingConfirmed(data(clientChatId = null))

        verify(masterBot, never()).sendMessage(any(), any())
        verify(clientBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `master notification NEVER uses clientBot even if masterChatId present`() {
        notificationService.notifyMasterNewBooking(data())

        verify(clientBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `reminder sends to client via clientBot`() {
        notificationService.notifyReminder(data(masterChatId = null), 1)

        verify(clientBot).sendMessage(eq(200L), any())
        verify(masterBot, never()).sendMessage(any(), any())
    }

    @Test
    fun `reminder sends to master via masterBot`() {
        notificationService.notifyReminder(data(clientChatId = null), 1)

        verify(masterBot).sendMessage(eq(100L), any())
        verify(clientBot, never()).sendMessage(any(), any())
    }

    // --- Timezone-aware formatting (S6) ---

    @Test
    fun `notifyMasterNewBooking formats time in master timezone`() {
        // startsAt = 2025-06-02T10:00:00Z, Moscow = UTC+3 → 13:00
        notificationService.notifyMasterNewBooking(data(masterTimezone = "Europe/Moscow"))

        verify(masterBot).sendMessage(eq(100L), argThat { contains("13:00") })
    }

    @Test
    fun `notifyReminder formats time in master timezone`() {
        notificationService.notifyReminder(data(masterTimezone = "Europe/Moscow"), 1)

        verify(clientBot).sendMessage(eq(200L), argThat { contains("13:00") })
    }

    @Test
    fun `notification with invalid timezone falls back to UTC`() {
        notificationService.notifyMasterNewBooking(data(masterTimezone = "Invalid/Zone"))

        verify(masterBot).sendMessage(eq(100L), argThat { contains("10:00") })
    }

    @Test
    fun `BookingNotificationData defaults masterTimezone to UTC`() {
        val defaultData = BookingNotificationData(
            masterChatId = 100L,
            clientChatId = 200L,
            masterId = java.util.UUID.randomUUID(),
            clientId = java.util.UUID.randomUUID(),
            masterDisplayName = "Test",
            serviceName = "Test",
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
        )
        assertEquals("UTC", defaultData.masterTimezone)
    }

    // --- Payment line in notifications ---

    @Test
    fun `notifyMasterNewBooking FULL_CARD includes post-visit note`() {
        notificationService.notifyMasterNewBooking(
            data(priceKopecks = 200_000, paymentMode = PaymentMode.FULL_CARD)
        )
        verify(masterBot).sendMessage(eq(100L), argThat {
            contains("Оплата: 💳") && contains("000₽") && contains("списание после визита")
        })
    }

    @Test
    fun `notifyMasterNewBooking DEPOSIT_PLUS_CASH includes card and cash`() {
        notificationService.notifyMasterNewBooking(
            data(priceKopecks = 200_000, paymentMode = PaymentMode.DEPOSIT_PLUS_CASH, depositPercent = 20)
        )
        verify(masterBot).sendMessage(eq(100L), argThat { contains("💳") && contains("💵") })
    }

    @Test
    fun `notifyMasterNewBooking null paymentMode omits payment line`() {
        notificationService.notifyMasterNewBooking(data())
        verify(masterBot).sendMessage(eq(100L), argThat { !contains("Оплата:") })
    }

    @Test
    fun `notifyMasterNewBooking zero price omits payment line`() {
        notificationService.notifyMasterNewBooking(
            data(priceKopecks = 0, paymentMode = PaymentMode.FULL_CARD)
        )
        verify(masterBot).sendMessage(eq(100L), argThat { !contains("Оплата:") })
    }

    @Test
    fun `notifyClientBookingConfirmed FULL_CARD includes post-visit note`() {
        notificationService.notifyClientBookingConfirmed(
            data(priceKopecks = 200_000, paymentMode = PaymentMode.FULL_CARD)
        )
        verify(clientBot).sendMessage(eq(200L), argThat {
            contains("Оплата: 💳") && contains("списание после визита")
        })
    }

    @Test
    fun `notifyBookingCancelled by CLIENT with FULL_CARD late cancel shows retained`() {
        notificationService.notifyBookingCancelled(
            data(
                cancelledBy = CancelledBy.CLIENT,
                isLateCancellation = true,
                priceKopecks = 200_000,
                paymentMode = PaymentMode.FULL_CARD,
            )
        )
        verify(masterBot).sendMessage(eq(100L), argThat { contains("удержан") })
    }

    @Test
    fun `notifyBookingCancelled by CLIENT with FULL_CARD early cancel no retained`() {
        notificationService.notifyBookingCancelled(
            data(
                cancelledBy = CancelledBy.CLIENT,
                isLateCancellation = false,
                priceKopecks = 200_000,
                paymentMode = PaymentMode.FULL_CARD,
            )
        )
        verify(masterBot).sendMessage(eq(100L), argThat {
            contains("Оплата:") && contains("💳 2") && !contains("удержан") && !contains("списание после визита")
        })
    }

    @Test
    fun `notifyBookingCancelled by MASTER with DEPOSIT_PLUS_CASH includes payment line`() {
        notificationService.notifyBookingCancelled(
            data(cancelledBy = CancelledBy.MASTER, priceKopecks = 200_000, paymentMode = PaymentMode.DEPOSIT_PLUS_CASH)
        )
        verify(clientBot).sendMessage(eq(200L), argThat { contains("💳") && contains("💵") })
    }

    @Test
    fun `notifyClientBookingCompleted FULL_CARD no post-visit note`() {
        notificationService.notifyClientBookingCompleted(
            data(priceKopecks = 200_000, paymentMode = PaymentMode.FULL_CARD)
        )
        verify(clientBot).sendMessage(eq(200L), argThat {
            contains("Оплата:") && contains("💳") && !contains("списание после визита")
        })
    }

    @Test
    fun `notifyMasterBookingNoShow FULL_CARD shows retained`() {
        notificationService.notifyMasterBookingNoShow(
            data(priceKopecks = 200_000, paymentMode = PaymentMode.FULL_CARD)
        )
        verify(masterBot).sendMessage(eq(100L), argThat { contains("удержан") })
    }

    @Test
    fun `notifyAutoNoShow FULL_CARD shows retained`() {
        notificationService.notifyAutoNoShow(
            data(priceKopecks = 200_000, paymentMode = PaymentMode.FULL_CARD)
        )
        verify(masterBot).sendMessage(eq(100L), argThat { contains("удержан") })
    }

    @Test
    fun `notifyReminder FULL_CARD includes post-visit note`() {
        notificationService.notifyReminder(
            data(priceKopecks = 200_000, paymentMode = PaymentMode.FULL_CARD), 24
        )
        verify(clientBot).sendMessage(eq(200L), argThat {
            contains("Оплата:") && contains("списание после визита")
        })
    }

    @Test
    fun `notifyReminder null paymentMode omits payment line`() {
        notificationService.notifyReminder(data(), 1)
        verify(clientBot).sendMessage(eq(200L), argThat { !contains("Оплата:") })
    }

    // --- Backward compatibility ---

    @Test
    fun `BookingNotificationData defaults payment fields for backward compat`() {
        val defaultData = BookingNotificationData(
            masterChatId = 100L,
            clientChatId = 200L,
            masterId = java.util.UUID.randomUUID(),
            clientId = java.util.UUID.randomUUID(),
            masterDisplayName = "Test",
            serviceName = "Test",
            startsAt = Instant.parse("2025-06-02T10:00:00Z"),
        )
        assertEquals(0, defaultData.priceKopecks)
        assertEquals(null, defaultData.paymentMode)
        assertEquals(null, defaultData.depositPercent)
    }
}
