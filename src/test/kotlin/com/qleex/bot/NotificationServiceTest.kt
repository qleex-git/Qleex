package com.qleex.bot

import com.qleex.bookings.enums.CancelledBy
import com.qleex.bot.dto.BookingNotificationData
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant

@ExtendWith(MockitoExtension::class)
class NotificationServiceTest {

    @Mock lateinit var telegramBotClient: TelegramBotClient

    private lateinit var notificationService: NotificationService

    private fun data(
        masterChatId: Long? = 100L,
        clientChatId: Long? = 200L,
        cancelledBy: CancelledBy? = null,
        cancelReason: String? = null,
        isLateCancellation: Boolean = false,
    ) = BookingNotificationData(
        masterChatId = masterChatId,
        clientChatId = clientChatId,
        masterDisplayName = "Master Name",
        serviceName = "Haircut",
        startsAt = Instant.parse("2025-06-02T10:00:00Z"),
        cancelledBy = cancelledBy,
        cancelReason = cancelReason,
        isLateCancellation = isLateCancellation,
    )

    @BeforeEach
    fun setUp() {
        notificationService = NotificationService(telegramBotClient)
    }

    // --- notifyMasterNewBooking ---

    @Test
    fun `notifyMasterNewBooking sends message to master`() {
        notificationService.notifyMasterNewBooking(data())

        verify(telegramBotClient).sendMessage(eq(100L), argThat { contains("Новая запись") })
    }

    @Test
    fun `notifyMasterNewBooking skips when masterChatId is null`() {
        notificationService.notifyMasterNewBooking(data(masterChatId = null))

        verify(telegramBotClient, never()).sendMessage(any(), any())
    }

    // --- notifyClientBookingConfirmed ---

    @Test
    fun `notifyClientBookingConfirmed sends to client`() {
        notificationService.notifyClientBookingConfirmed(data())

        verify(telegramBotClient).sendMessage(eq(200L), argThat { contains("подтверждена") })
    }

    @Test
    fun `notifyClientBookingConfirmed skips when clientChatId is null`() {
        notificationService.notifyClientBookingConfirmed(data(clientChatId = null))

        verify(telegramBotClient, never()).sendMessage(any(), any())
    }

    // --- notifyBookingCancelled ---

    @Test
    fun `notifyBookingCancelled by CLIENT sends to master`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.CLIENT))

        verify(telegramBotClient).sendMessage(eq(100L), argThat { contains("отменена клиентом") })
    }

    @Test
    fun `notifyBookingCancelled by MASTER sends to client`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.MASTER))

        verify(telegramBotClient).sendMessage(eq(200L), argThat { contains("отменена мастером") })
    }

    @Test
    fun `notifyBookingCancelled by SYSTEM sends to client`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.SYSTEM))

        verify(telegramBotClient).sendMessage(eq(200L), argThat { contains("отменена системой") })
    }

    @Test
    fun `notifyBookingCancelled by CLIENT includes reason`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.CLIENT, cancelReason = "Changed plans"))

        verify(telegramBotClient).sendMessage(eq(100L), argThat { contains("Changed plans") })
    }

    @Test
    fun `notifyBookingCancelled by CLIENT skips when masterChatId is null`() {
        notificationService.notifyBookingCancelled(data(masterChatId = null, cancelledBy = CancelledBy.CLIENT))

        verify(telegramBotClient, never()).sendMessage(any(), any())
    }

    @Test
    fun `notifyBookingCancelled with null cancelledBy does nothing`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = null))

        verify(telegramBotClient, never()).sendMessage(any(), any())
    }

    // --- notifyReminder ---

    @Test
    fun `notifyReminder sends to both client and master`() {
        notificationService.notifyReminder(data(), 24)

        verify(telegramBotClient).sendMessage(eq(200L), argThat { contains("24 часов") })
        verify(telegramBotClient).sendMessage(eq(100L), argThat { contains("24 часов") })
    }

    @Test
    fun `notifyReminder 1 hour uses singular form`() {
        notificationService.notifyReminder(data(), 1)

        verify(telegramBotClient).sendMessage(eq(200L), argThat { contains("1 час") })
    }

    @Test
    fun `notifyReminder skips null chatIds`() {
        notificationService.notifyReminder(data(masterChatId = null, clientChatId = null), 24)

        verify(telegramBotClient, never()).sendMessage(any(), any())
    }

    // --- Late cancellation label ---

    @Test
    fun `notifyBookingCancelled by CLIENT includes late label`() {
        notificationService.notifyBookingCancelled(data(cancelledBy = CancelledBy.CLIENT, isLateCancellation = true))

        verify(telegramBotClient).sendMessage(eq(100L), argThat { contains("Поздняя отмена") })
    }

    // --- notifyAutoNoShow ---

    @Test
    fun `notifyAutoNoShow sends to master`() {
        notificationService.notifyAutoNoShow(data())

        verify(telegramBotClient).sendMessage(eq(100L), argThat { contains("Неявка клиента") })
    }
}
