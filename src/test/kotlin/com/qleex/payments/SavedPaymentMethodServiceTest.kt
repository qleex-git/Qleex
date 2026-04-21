package com.qleex.payments

import com.qleex.audit.AuditService
import com.qleex.common.config.AppUrlProperties
import com.qleex.common.exception.NotFoundException
import com.qleex.payments.entity.CardBindingIntent
import com.qleex.payments.entity.SavedPaymentMethod
import com.qleex.payments.enums.*
import com.qleex.payments.provider.*
import com.qleex.payments.repository.CardBindingIntentRepository
import com.qleex.payments.repository.SavedPaymentMethodRepository
import com.qleex.testUser
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import java.time.Instant
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class SavedPaymentMethodServiceTest {

    @Mock
    lateinit var savedPaymentMethodRepository: SavedPaymentMethodRepository

    @Mock
    lateinit var cardBindingIntentRepository: CardBindingIntentRepository

    @Mock
    lateinit var providerPort: PaymentProviderPort

    @Mock
    lateinit var auditService: AuditService

    private lateinit var service: SavedPaymentMethodService

    private val user = testUser()
    private val userId = user.id!!

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    @BeforeEach
    fun setUp() {
        service = SavedPaymentMethodService(
            savedPaymentMethodRepository,
            cardBindingIntentRepository,
            providerPort,
            AppUrlProperties(clientBaseUrl = "https://qleex.com"),
            DeviceTrustProperties(),
            auditService,
            paymentFlowProperties = PaymentFlowProperties(provider = "STUB"),
            clock = java.time.Clock.systemUTC(),
        )
    }

    @Test
    fun `listForUser returns only active methods`() {
        val active = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_1",
            status = SavedPaymentMethodStatus.ACTIVE,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, UUID.randomUUID()) }

        val deactivated = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_2",
            status = SavedPaymentMethodStatus.DEACTIVATED,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, UUID.randomUUID()) }

        whenever(savedPaymentMethodRepository.findByUserId(userId)).thenReturn(listOf(active, deactivated))

        val result = service.listForUser(userId)

        assertEquals(1, result.size)
        assertEquals(active.id, result[0].id)
    }

    @Test
    fun `listEligibleForCheckout returns only active BANK_CARD`() {
        val card = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_1",
            status = SavedPaymentMethodStatus.ACTIVE,
            paymentMethodType = PaymentMethodType.BANK_CARD,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, UUID.randomUUID()) }

        whenever(savedPaymentMethodRepository.findActiveByUserId(userId)).thenReturn(listOf(card))

        val result = service.listEligibleForCheckout(userId)

        assertEquals(1, result.size)
        assertEquals(card.id, result[0].id)
    }

    @Test
    fun `getActiveForUser returns method`() {
        val methodId = UUID.randomUUID()
        val method = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_1",
            status = SavedPaymentMethodStatus.ACTIVE,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, methodId) }

        whenever(savedPaymentMethodRepository.findActiveByUserIdAndId(userId, methodId)).thenReturn(method)

        val result = service.getActiveForUser(userId, methodId)

        assertEquals(methodId, result.id)
    }

    @Test
    fun `getActiveForUser throws NotFoundException when not found`() {
        val methodId = UUID.randomUUID()
        whenever(savedPaymentMethodRepository.findActiveByUserIdAndId(userId, methodId)).thenReturn(null)

        assertThrows(NotFoundException::class.java) {
            service.getActiveForUser(userId, methodId)
        }
    }

    @Test
    fun `setDefault removes previous default and sets new`() {
        val oldDefaultId = UUID.randomUUID()
        val newDefaultId = UUID.randomUUID()

        val oldDefault = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_old",
            status = SavedPaymentMethodStatus.ACTIVE,
            isDefault = true,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, oldDefaultId) }

        val newDefault = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_new",
            status = SavedPaymentMethodStatus.ACTIVE,
            isDefault = false,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, newDefaultId) }

        whenever(savedPaymentMethodRepository.findActiveByUserIdAndId(userId, newDefaultId)).thenReturn(newDefault)
        whenever(savedPaymentMethodRepository.findDefaultByUserIdAndStatus(userId, SavedPaymentMethodStatus.ACTIVE))
            .thenReturn(oldDefault)
        whenever(savedPaymentMethodRepository.save(any<SavedPaymentMethod>())).thenAnswer { it.arguments[0] }

        service.setDefault(userId, newDefaultId)

        assertFalse(oldDefault.isDefault)
        assertTrue(newDefault.isDefault)
        verify(savedPaymentMethodRepository, times(2)).save(any<SavedPaymentMethod>())
    }

    @Test
    fun `deactivate sets status to DEACTIVATED with reason`() {
        val methodId = UUID.randomUUID()
        val method = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_1",
            status = SavedPaymentMethodStatus.ACTIVE,
            isDefault = true,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, methodId) }

        whenever(savedPaymentMethodRepository.findByUserIdAndId(userId, methodId)).thenReturn(method)
        whenever(savedPaymentMethodRepository.save(any<SavedPaymentMethod>())).thenAnswer { it.arguments[0] }

        service.deactivate(userId, methodId)

        assertEquals(SavedPaymentMethodStatus.DEACTIVATED, method.status)
        assertEquals(PaymentMethodDeactivationReason.USER_REQUEST, method.deactivationReason)
        assertFalse(method.isDefault)
        assertNotNull(method.deactivatedAt)
        verify(savedPaymentMethodRepository).save(method)
    }

    @Test
    fun `deactivate is idempotent for already deactivated method`() {
        val methodId = UUID.randomUUID()
        val method = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_1",
            status = SavedPaymentMethodStatus.DEACTIVATED,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, methodId) }

        whenever(savedPaymentMethodRepository.findByUserIdAndId(userId, methodId)).thenReturn(method)

        service.deactivate(userId, methodId)

        verify(savedPaymentMethodRepository, never()).save(any<SavedPaymentMethod>())
    }

    @Test
    fun `initiateBinding creates intent and calls provider`() {
        val intentId = UUID.randomUUID()
        val externalPaymentId = "ext_pay_123"
        val confirmationUrl = "https://securepay.tinkoff.ru/confirm"

        whenever(cardBindingIntentRepository.save(any<CardBindingIntent>())).thenAnswer {
            val intent = it.arguments[0] as CardBindingIntent
            setId(intent, intentId)
            intent
        }

        whenever(providerPort.bindCard(any())).thenReturn(
            BindCardResponse(
                externalPaymentId = externalPaymentId,
                confirmationUrl = confirmationUrl,
            )
        )

        val result = service.initiateBinding(user, "device123", "1.2.3.4", "Mozilla/5.0")

        assertEquals(intentId, result.intentId)
        assertEquals(confirmationUrl, result.confirmationUrl)
        verify(providerPort).bindCard(any())
        verify(cardBindingIntentRepository, times(2)).save(any<CardBindingIntent>())
    }

    @Test
    fun `activateFromWebhook activates binding intent and creates saved method`() {
        val externalPaymentId = "ext_pay_123"
        val intentId = UUID.randomUUID()

        val intent = CardBindingIntent(
            user = user,
            deviceId = "device123",
            provider = PaymentProvider.STUB,
            providerIdempotenceKey = UUID.randomUUID(),
            consentGivenAt = Instant.now(),
            consentIp = "1.2.3.4",
            consentUserAgent = "Mozilla/5.0",
            expiresAt = Instant.now().plusSeconds(1800),
        ).also {
            setId(it, intentId)
            it.externalPaymentId = externalPaymentId
        }

        val details = ProviderPaymentMethodDetails(
            paymentMethodId = externalPaymentId,
            active = true,
            cardType = "Visa",
            cardLast4 = "4242",
            cardExpiryMonth = 12,
            cardExpiryYear = 2027,
        )

        whenever(cardBindingIntentRepository.findPendingByExternalPaymentId(externalPaymentId)).thenReturn(intent)
        whenever(providerPort.getPaymentMethodDetails(externalPaymentId)).thenReturn(details)
        whenever(savedPaymentMethodRepository.findByProviderPaymentMethodId(externalPaymentId)).thenReturn(null)
        whenever(savedPaymentMethodRepository.findActiveDuplicate(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(savedPaymentMethodRepository.findActiveByUserId(userId)).thenReturn(emptyList())
        whenever(savedPaymentMethodRepository.save(any<SavedPaymentMethod>())).thenAnswer {
            val m = it.arguments[0] as SavedPaymentMethod
            if (m.id == null) setId(m, UUID.randomUUID())
            m
        }
        whenever(cardBindingIntentRepository.save(any<CardBindingIntent>())).thenAnswer { it.arguments[0] }

        service.activateFromWebhook(externalPaymentId)

        assertEquals("COMPLETED", intent.status)
        assertNotNull(intent.completedAt)
        verify(savedPaymentMethodRepository).save(any<SavedPaymentMethod>())
    }

    @Test
    fun `activateFromWebhook ignores when no pending intent found`() {
        whenever(cardBindingIntentRepository.findPendingByExternalPaymentId("ext_unknown")).thenReturn(null)

        service.activateFromWebhook("ext_unknown")

        verify(providerPort, never()).getPaymentMethodDetails(any())
        verify(savedPaymentMethodRepository, never()).save(any<SavedPaymentMethod>())
    }

    @Test
    fun `activateFromWebhook skips when payment method not active`() {
        val externalPaymentId = "ext_pay_inactive"
        val intentId = UUID.randomUUID()

        val intent = CardBindingIntent(
            user = user,
            provider = PaymentProvider.STUB,
            providerIdempotenceKey = UUID.randomUUID(),
            consentGivenAt = Instant.now(),
            expiresAt = Instant.now().plusSeconds(1800),
        ).also {
            setId(it, intentId)
            it.externalPaymentId = externalPaymentId
        }

        val details = ProviderPaymentMethodDetails(
            paymentMethodId = externalPaymentId,
            active = false,
        )

        whenever(cardBindingIntentRepository.findPendingByExternalPaymentId(externalPaymentId)).thenReturn(intent)
        whenever(providerPort.getPaymentMethodDetails(externalPaymentId)).thenReturn(details)

        service.activateFromWebhook(externalPaymentId)

        verify(savedPaymentMethodRepository, never()).save(any<SavedPaymentMethod>())
    }

    @Test
    fun `saveFromPaymentResponse creates saved method`() {
        val providerMethodId = "pm_from_payment"
        val details = ProviderPaymentMethodDetails(
            paymentMethodId = providerMethodId,
            active = true,
            cardType = "MasterCard",
            cardLast4 = "1234",
            cardExpiryMonth = 6,
            cardExpiryYear = 2028,
        )
        val consent = ConsentSnapshot(
            givenAt = Instant.now(),
            source = ConsentSource.CHECKOUT_SAVE,
            ip = "1.2.3.4",
            userAgent = "Chrome",
        )

        whenever(savedPaymentMethodRepository.findByProviderPaymentMethodId(providerMethodId)).thenReturn(null)
        whenever(savedPaymentMethodRepository.findActiveDuplicate(any(), any(), any(), any(), any())).thenReturn(null)
        whenever(savedPaymentMethodRepository.findActiveByUserId(userId)).thenReturn(emptyList())
        whenever(savedPaymentMethodRepository.save(any<SavedPaymentMethod>())).thenAnswer {
            val m = it.arguments[0] as SavedPaymentMethod
            if (m.id == null) setId(m, UUID.randomUUID())
            m
        }

        val result = service.saveFromPaymentResponse(userId, user, providerMethodId, details, consent)

        assertEquals(SavedPaymentMethodStatus.ACTIVE, result.status)
        assertEquals(BindingSource.PAYMENT, result.bindingSource)
        assertEquals("MasterCard", result.cardType)
        assertEquals("1234", result.cardLast4)
        assertTrue(result.isDefault) // first card becomes default
        verify(savedPaymentMethodRepository).save(any<SavedPaymentMethod>())
    }

    @Test
    fun `classifyProviderFailure returns Definitive for permission_revoked`() {
        val result = service.classifyProviderFailure("permission_revoked")

        assertTrue(result is FailureClassification.Definitive)
        assertEquals(
            PaymentMethodDeactivationReason.PROVIDER_PERMISSION_REVOKED,
            (result as FailureClassification.Definitive).reason,
        )
    }

    @Test
    fun `classifyProviderFailure returns SoftDecline for insufficient_funds`() {
        val result = service.classifyProviderFailure("insufficient_funds")

        assertEquals(FailureClassification.SoftDecline, result)
    }

    @Test
    fun `classifyProviderFailure returns INVESTIGATE for unknown reason`() {
        val result = service.classifyProviderFailure("some_unknown_reason")

        assertEquals(FailureClassification.INVESTIGATE, result)
    }

    @Test
    fun `deactivateAllForAccountDeletion deactivates all active methods`() {
        val method1 = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_1",
            status = SavedPaymentMethodStatus.ACTIVE,
            isDefault = true,
            bindingSource = BindingSource.PAYMENT,
        ).also { setId(it, UUID.randomUUID()) }

        val method2 = SavedPaymentMethod(
            user = user,
            providerPaymentMethodId = "pm_2",
            status = SavedPaymentMethodStatus.ACTIVE,
            isDefault = false,
            bindingSource = BindingSource.ZERO_AMOUNT_BIND,
        ).also { setId(it, UUID.randomUUID()) }

        whenever(savedPaymentMethodRepository.findActiveByUserId(userId)).thenReturn(listOf(method1, method2))
        whenever(savedPaymentMethodRepository.save(any<SavedPaymentMethod>())).thenAnswer { it.arguments[0] }

        service.deactivateAllForAccountDeletion(userId)

        assertEquals(SavedPaymentMethodStatus.DEACTIVATED, method1.status)
        assertEquals(PaymentMethodDeactivationReason.ACCOUNT_DELETION, method1.deactivationReason)
        assertFalse(method1.isDefault)
        assertNotNull(method1.deactivatedAt)

        assertEquals(SavedPaymentMethodStatus.DEACTIVATED, method2.status)
        assertEquals(PaymentMethodDeactivationReason.ACCOUNT_DELETION, method2.deactivationReason)
        assertNotNull(method2.deactivatedAt)

        verify(savedPaymentMethodRepository, times(2)).save(any<SavedPaymentMethod>())
    }
}
