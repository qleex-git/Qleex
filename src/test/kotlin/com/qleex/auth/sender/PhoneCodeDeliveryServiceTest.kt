package com.qleex.auth.sender

import com.qleex.auth.otp.OtpCodeRepository
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness
import org.springframework.transaction.PlatformTransactionManager
import java.util.UUID

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PhoneCodeDeliveryServiceTest {

    @Mock lateinit var telegramGateway: TelegramGatewayClient

    @Mock lateinit var smsSender: SmsSender

    @Mock lateinit var otpCodeRepository: OtpCodeRepository

    @Mock lateinit var transactionManager: PlatformTransactionManager

    private lateinit var meterRegistry: SimpleMeterRegistry
    private val otpId = UUID.randomUUID()

    private fun createService(
        tgGateway: TelegramGatewayClient? = telegramGateway,
        sms: SmsSender? = smsSender,
        fallbackMode: SenderProperties.FallbackMode = SenderProperties.FallbackMode.ON_ERROR,
    ): PhoneCodeDeliveryService {
        val props = SenderProperties(
            telegramGateway = SenderProperties.TelegramGatewayProps(
                enabled = tgGateway != null,
                fallbackMode = fallbackMode,
                fallbackDelaySeconds = 1,
            ),
        )
        return PhoneCodeDeliveryService(
            telegramGateway = tgGateway,
            smsSender = sms,
            otpCodeRepository = otpCodeRepository,
            transactionManager = transactionManager,
            props = props,
            meterRegistry = meterRegistry,
            clock = java.time.Clock.systemUTC(),
        )
    }

    @BeforeEach
    fun setUp() {
        meterRegistry = SimpleMeterRegistry()
    }

    @Test
    fun `TELEGRAM channel with TG success returns TELEGRAM`() {
        whenever(telegramGateway.sendVerificationMessage(any(), any(), anyOrNull()))
            .thenReturn(GatewaySendResult("req-123"))

        val service = createService()
        val result = service.send("+79991234567", "123456", DeliveryChannel.TELEGRAM, otpId)

        assertEquals(DeliveryChannel.TELEGRAM, result.channel)
        assertEquals("req-123", result.requestId)
    }

    @Test
    fun `TELEGRAM channel with TG fail and ON_ERROR falls back to SMS`() {
        whenever(telegramGateway.sendVerificationMessage(any(), any(), anyOrNull()))
            .thenThrow(SenderException("tg_gateway", null, "fail"))

        val service = createService(fallbackMode = SenderProperties.FallbackMode.ON_ERROR)
        val result = service.send("+79991234567", "123456", DeliveryChannel.TELEGRAM, otpId)

        assertEquals(DeliveryChannel.SMS, result.channel)
        verify(smsSender).sendSms(eq("+79991234567"), argThat { contains("123456") })
    }

    @Test
    fun `TELEGRAM channel with TG fail and DISABLED throws`() {
        whenever(telegramGateway.sendVerificationMessage(any(), any(), anyOrNull()))
            .thenThrow(SenderException("tg_gateway", null, "fail"))

        val service = createService(fallbackMode = SenderProperties.FallbackMode.DISABLED)

        assertThrows(SenderException::class.java) {
            service.send("+79991234567", "123456", DeliveryChannel.TELEGRAM, otpId)
        }
    }

    @Test
    fun `TELEGRAM channel with TG disabled (null) falls back to SMS`() {
        val service = createService(tgGateway = null)
        val result = service.send("+79991234567", "123456", DeliveryChannel.TELEGRAM, otpId)

        assertEquals(DeliveryChannel.SMS, result.channel)
        verify(smsSender).sendSms(eq("+79991234567"), argThat { contains("123456") })
    }

    @Test
    fun `SMS channel sends SMS directly`() {
        val service = createService()
        val result = service.send("+79991234567", "123456", DeliveryChannel.SMS, otpId)

        assertEquals(DeliveryChannel.SMS, result.channel)
        verify(smsSender).sendSms(eq("+79991234567"), argThat { contains("123456") })
        verify(telegramGateway, never()).sendVerificationMessage(any(), any(), anyOrNull())
    }

    @Test
    fun `no senders available throws SenderException`() {
        val service = createService(tgGateway = null, sms = null)

        assertThrows(SenderException::class.java) {
            service.send("+79991234567", "123456", DeliveryChannel.SMS, otpId)
        }
    }

    @Test
    fun `TG fallback with ON_ERROR - TG success does not send SMS`() {
        whenever(telegramGateway.sendVerificationMessage(any(), any(), anyOrNull()))
            .thenReturn(GatewaySendResult("req-123"))

        val service = createService(fallbackMode = SenderProperties.FallbackMode.ON_ERROR)
        service.send("+79991234567", "123456", DeliveryChannel.TELEGRAM, otpId)

        verify(smsSender, never()).sendSms(any(), any())
    }

    @Test
    fun `maskPhone masks correctly`() {
        assertEquals("+799******67", maskPhone("+79991234567"))
        assertEquals("***", maskPhone("+79"))
    }

    @Test
    fun `TG disabled fallback to SMS sends via smsSender`() {
        val service = createService(tgGateway = null)
        service.send("+79991234567", "654321", DeliveryChannel.TELEGRAM, otpId)

        verify(smsSender).sendSms(eq("+79991234567"), argThat { contains("654321") })
    }

    @Test
    fun `TELEGRAM channel with TG fail and ON_ERROR sends SMS with correct message`() {
        whenever(telegramGateway.sendVerificationMessage(any(), any(), anyOrNull()))
            .thenThrow(SenderException("tg_gateway", null, "fail"))

        val service = createService(fallbackMode = SenderProperties.FallbackMode.ON_ERROR)
        service.send("+79991234567", "999888", DeliveryChannel.TELEGRAM, otpId)

        verify(smsSender).sendSms(eq("+79991234567"), eq("Qleex: код 999888"))
    }
}
