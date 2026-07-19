package com.qleex.notifications.push

import com.qleex.notifications.delivery.DeliveryResult
import com.qleex.notifications.entity.NotificationDelivery
import com.qleex.notifications.enums.DeliveryStatus
import com.qleex.notifications.enums.FailureClass
import com.qleex.notifications.push.entity.PushDeliveryAttempt
import com.qleex.notifications.push.enums.PushPlatform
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
    private val appBadgeCountService: AppBadgeCountService,
) {
    private val log = LoggerFactory.getLogger(PushDeliveryOrchestrator::class.java)

    fun deliver(delivery: NotificationDelivery, payload: PushPayload): DeliveryResult {
        val userId = requireNotNull(delivery.user.id) { "NotificationDelivery.user.id must not be null" }
        val endpoints = endpointService.getActiveEndpoints(userId)
        if (endpoints.isEmpty()) {
            return DeliveryResult.Failed(FailureClass.INVALID_RECIPIENT, "No active push endpoints")
        }

        // Enrich with the recipient's unread count for the browser Badging API —
        // but ONLY when there's a web endpoint, since `unread` is serialised solely
        // by the web-push payload (native APNs/FCM/RuStore/HMS mappers ignore it).
        // This skips the two COUNT queries entirely for native-only recipients.
        // A count-query failure must never block delivery — fall back to the
        // un-enriched payload (the service worker then shows a dot instead of a number).
        val enrichedPayload = if (endpoints.any { it.platform == PushPlatform.WEB }) {
            runCatching {
                payload.copy(unread = appBadgeCountService.countFor(delivery.user))
            }.getOrDefault(payload)
        } else {
            payload
        }

        var anySuccess = false
        var anyAttempted = false
        var allPermanent = true

        for (ep in endpoints) {
            val transport = transports.firstOrNull { it.supports(ep.platform, ep.provider) }
            if (transport == null) {
                // No transport bean for this (platform, provider) — e.g. the endpoint registered for a
                // provider whose delivery flag is still off during a staged rollout. This is a routing
                // gap, not a delivery failure: don't touch the endpoint's failure count and don't let it
                // masquerade as a permanent failure below.
                log.warn("push.orchestrator: no transport for platform={} provider={}", ep.platform, ep.provider)
                meterRegistry.counter(
                    "push.delivery",
                    "platform", ep.platform.name,
                    "provider", ep.provider.name,
                    "result", "no_transport",
                ).increment()
                continue
            }
            anyAttempted = true

            val result = transport.send(ep, enrichedPayload, enrichedPayload.ttlSeconds)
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
                    val transient = result.failureClass == FailureClass.TRANSIENT ||
                        result.failureClass == FailureClass.RATE_LIMITED
                    if (transient) {
                        // A provider outage / stale server-side auth token is not the device's fault —
                        // record it without counting toward the endpoint's prune threshold.
                        endpointService.markTransientFailure(epId)
                        allPermanent = false
                    } else {
                        endpointService.markFailure(epId, permanent = true)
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
        } else if (!anyAttempted) {
            // Endpoints exist but none had a matching transport — a rollout/config gap that clears
            // itself once the provider's delivery flag is enabled. Transient, not a permanent failure.
            DeliveryResult.Failed(FailureClass.TRANSIENT, "No transport for any active push endpoint")
        } else if (allPermanent) {
            DeliveryResult.Failed(FailureClass.PERMANENT, "All push endpoints failed permanently")
        } else {
            DeliveryResult.Failed(FailureClass.TRANSIENT, "All push endpoints failed (transient)")
        }
    }
}
