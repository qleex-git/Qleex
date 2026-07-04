package com.qleex.notifications.push

import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.entity.PushDeliveryAttempt
import com.qleex.notifications.push.payload.PushPayload
import com.qleex.notifications.push.repository.PushDeliveryAttemptRepository
import com.qleex.notifications.push.transport.PushTransport
import com.qleex.notifications.push.transport.PushTransportResult
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class PushDeliveryOrchestrator(
    private val endpointService: PushEndpointService,
    private val transports: List<PushTransport>,
    private val attemptRepository: PushDeliveryAttemptRepository,
    private val meterRegistry: MeterRegistry,
) {
    private val log = LoggerFactory.getLogger(PushDeliveryOrchestrator::class.java)

    fun deliver(delivery: NotificationDelivery, payload: PushPayload): DeliveryResult {
        val userId = requireNotNull(delivery.user.id) { "NotificationDelivery.user.id must not be null" }
        val endpoints = endpointService.getActiveEndpoints(userId)
        if (endpoints.isEmpty()) {
            return DeliveryResult.Failed(FailureClass.INVALID_RECIPIENT, "No active push endpoints")
        }

        var anySuccess = false
        var allPermanent = true

        for (ep in endpoints) {
            val transport = transports.firstOrNull { it.supports(ep.platform, ep.provider) }
            if (transport == null) {
                log.debug("push.orchestrator: no transport for platform={} provider={}", ep.platform, ep.provider)
                continue
            }

            val result = transport.send(ep, payload, payload.ttlSeconds)
            val epId = requireNotNull(ep.id) { "PushEndpoint.id must not be null" }

            val attempt = PushDeliveryAttempt(
                delivery = delivery,
                pushEndpoint = ep,
                status = when (result) {
                    is PushTransportResult.Success -> DeliveryStatus.SENT
                    is PushTransportResult.Failed -> DeliveryStatus.FAILED
                },
                providerStatus = when (result) {
                    is PushTransportResult.Success -> null
                    is PushTransportResult.Failed -> result.statusCode
                },
                failureClass = when (result) {
                    is PushTransportResult.Success -> null
                    is PushTransportResult.Failed -> result.failureClass
                },
                errorMessage = when (result) {
                    is PushTransportResult.Success -> null
                    is PushTransportResult.Failed -> result.message
                },
            )
            attemptRepository.save(attempt)

            when (result) {
                is PushTransportResult.Success -> {
                    endpointService.markSuccess(epId)
                    anySuccess = true
                    meterRegistry.counter(
                        "push.delivery",
                        "platform", ep.platform.name,
                        "provider", ep.provider.name,
                        "result", "success",
                    ).increment()
                }
                is PushTransportResult.Failed -> {
                    val permanent = result.failureClass == FailureClass.INVALID_RECIPIENT ||
                        result.failureClass == FailureClass.PERMANENT
                    endpointService.markFailure(epId, permanent)
                    if (result.failureClass == FailureClass.TRANSIENT || result.failureClass == FailureClass.RATE_LIMITED) {
                        allPermanent = false
                    }
                    meterRegistry.counter(
                        "push.delivery",
                        "platform", ep.platform.name,
                        "provider", ep.provider.name,
                        "result", "failed",
                    ).increment()
                }
            }
        }

        return if (anySuccess) {
            DeliveryResult.Sent()
        } else if (allPermanent) {
            DeliveryResult.Failed(FailureClass.PERMANENT, "All push endpoints failed permanently")
        } else {
            DeliveryResult.Failed(FailureClass.TRANSIENT, "All push endpoints failed (transient)")
        }
    }
}
