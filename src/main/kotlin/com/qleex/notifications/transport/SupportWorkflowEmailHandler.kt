package com.qleex.notifications.transport

import com.qleex.notifications.delivery.DeliveryResult
import org.springframework.stereotype.Component
import java.util.Locale

/**
 * Phase C2.3 — extracted from LifecycleEmailService 810-LoC monolith.
 *
 * Support-staff workflow emails: ticketing lifecycle + refund-failure
 * escalation. All templates target SUPPORT-role recipients with the
 * `-support` template suffix; no client/master variants exist.
 *
 * Methods: sendTicketAssigned / sendTicketNewUrgent /
 * sendTicketCustomerReplied / sendTicketQueueDigest / sendRefundFailed.
 *
 * The refund-failed mail sits in this handler (not the security one)
 * because the recipient is operational support staff working a queue,
 * not the end-user being alerted to an event on their own account.
 */
@Component
class SupportWorkflowEmailHandler(private val pipeline: EmailSendPipeline) {

    fun sendTicketAssigned(
        to: String,
        locale: Locale,
        ticketId: String,
        ticketSubject: String,
        ticketCategory: String,
        ticketSeverity: String,
        assignedBy: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "ticket-assigned-support",
            to = to,
            locale = locale,
            eventType = "TICKET_ASSIGNED_SUPPORT",
            extras = mapOf(
                "ticketId" to ticketId,
                "ticketSubject" to ticketSubject,
                "ticketCategory" to ticketCategory,
                "ticketSeverity" to ticketSeverity,
                "assignedBy" to assignedBy,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть тикет" else "Open ticket"),
            ),
        )
    }

    fun sendTicketNewUrgent(
        to: String,
        locale: Locale,
        ticketId: String,
        ticketSubject: String,
        ticketCategory: String,
        ticketSeverity: String,
        customerName: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "ticket-new-urgent-support",
            to = to,
            locale = locale,
            eventType = "TICKET_NEW_URGENT_SUPPORT",
            extras = mapOf(
                "ticketId" to ticketId,
                "ticketSubject" to ticketSubject,
                "ticketCategory" to ticketCategory,
                "ticketSeverity" to ticketSeverity,
                "customerName" to customerName,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть срочный тикет" else "Open urgent ticket"),
            ),
        )
    }

    fun sendTicketCustomerReplied(
        to: String,
        locale: Locale,
        ticketId: String,
        ticketSubject: String,
        customerName: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "ticket-customer-replied-support",
            to = to,
            locale = locale,
            eventType = "TICKET_CUSTOMER_REPLIED_SUPPORT",
            extras = mapOf(
                "ticketId" to ticketId,
                "ticketSubject" to ticketSubject,
                "customerName" to customerName,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть ответ" else "Read reply"),
            ),
        )
    }

    fun sendTicketQueueDigest(
        to: String,
        locale: Locale,
        openCount: Long,
        urgentCount: Long,
        slaRiskCount: Long,
        unassignedCount: Long,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "ticket-queue-digest-support",
            to = to,
            locale = locale,
            eventType = "TICKET_QUEUE_DIGEST_SUPPORT",
            extras = mapOf(
                "openCount" to openCount.toString(),
                "urgentCount" to urgentCount.toString(),
                "slaRiskCount" to slaRiskCount.toString(),
                "unassignedCount" to unassignedCount.toString(),
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть очередь" else "Open queue"),
            ),
        )
    }

    fun sendRefundFailed(
        to: String,
        locale: Locale,
        paymentId: String,
        customerName: String,
        amount: String,
        providerError: String,
        ctaUrl: String,
    ): DeliveryResult {
        val isRu = locale.language == "ru"
        return pipeline.send(
            template = "refund-failed-support",
            to = to,
            locale = locale,
            eventType = "REFUND_FAILED_SUPPORT",
            extras = mapOf(
                "paymentId" to paymentId,
                "customerName" to customerName,
                "amount" to amount,
                "providerError" to providerError,
                "ctaUrl" to ctaUrl,
                "ctaLabel" to (if (isRu) "Открыть платёж" else "Open payment"),
            ),
        )
    }
}
