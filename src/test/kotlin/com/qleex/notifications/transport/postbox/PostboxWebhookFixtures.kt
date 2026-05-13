package com.qleex.notifications.transport.postbox

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * JSON fixtures shaped exactly like the Yandex Postbox event-notifications written to Yandex
 * Data Streams (per [`yandex.cloud/ru/docs/postbox/concepts/notification`](https://yandex.cloud/ru/docs/postbox/concepts/notification)).
 *
 * Differences from AWS SES Firehose payloads — Postbox includes:
 *   * top-level `eventId`
 *   * `mail.identityId`
 * but omits SES-only fields:
 *   * `mail.sourceArn`, `mail.sendingAccountId`, `mail.headers[]`, `mail.tags{}`
 *   * `bounce.feedbackId`, `bounce.reportingMTA`
 *
 * The Cloud Function bridge wraps each YDS record in our HMAC envelope (top-level
 * `providerMessageId`, `eventType`, `occurredAt`) before POSTing to
 * `/api/v1/webhooks/postbox-bridge`. Fixtures here represent that wrapped shape — what
 * `PostboxWebhookEventDispatcher` actually sees.
 */
object PostboxWebhookFixtures {

    private val mapper = JsonMapper.builder().build()

    fun bouncePermanent(
        providerMessageId: String = "postbox-msg-001",
        recipientEmail: String = "user@example.com",
        diagnosticCode: String = "smtp; 550 5.1.1 The email account that you tried to reach does not exist",
        occurredAt: String = "2026-05-09T12:00:00Z",
    ): JsonNode = mapper.readTree(
        // language=json
        """
        {
          "providerMessageId": "$providerMessageId",
          "eventType": "Bounce",
          "occurredAt": "$occurredAt",
          "eventId": "evt-postbox-${'$'}$providerMessageId-bounce",
          "mail": {
            "messageId": "$providerMessageId",
            "identityId": "ymq.test.identity-1",
            "timestamp": "$occurredAt",
            "commonHeaders": {
              "from": ["Qleex <noreply@qleex.com>"],
              "to": ["$recipientEmail"],
              "subject": "Подтверждение бронирования"
            }
          },
          "bounce": {
            "bounceType": "Permanent",
            "bounceSubType": "Undetermined",
            "timestamp": "$occurredAt",
            "bouncedRecipients": [
              {
                "emailAddress": "$recipientEmail",
                "action": "failed",
                "status": "5.1.1",
                "diagnosticCode": "$diagnosticCode"
              }
            ]
          }
        }
        """.trimIndent(),
    )

    fun bounceTransient(
        providerMessageId: String = "postbox-msg-002",
        recipientEmail: String = "user@example.com",
        occurredAt: String = "2026-05-09T12:00:00Z",
    ): JsonNode = mapper.readTree(
        // language=json
        """
        {
          "providerMessageId": "$providerMessageId",
          "eventType": "Bounce",
          "occurredAt": "$occurredAt",
          "eventId": "evt-postbox-${'$'}$providerMessageId-tbounce",
          "mail": {
            "messageId": "$providerMessageId",
            "identityId": "ymq.test.identity-1",
            "timestamp": "$occurredAt"
          },
          "bounce": {
            "bounceType": "Transient",
            "bounceSubType": "MailboxFull",
            "timestamp": "$occurredAt",
            "bouncedRecipients": [
              { "emailAddress": "$recipientEmail", "action": "delayed", "status": "4.2.2",
                "diagnosticCode": "smtp; 452 4.2.2 The email account is over quota" }
            ]
          }
        }
        """.trimIndent(),
    )

    fun complaint(
        providerMessageId: String = "postbox-msg-003",
        recipientEmail: String = "spamflagger@example.com",
        occurredAt: String = "2026-05-09T12:00:00Z",
    ): JsonNode = mapper.readTree(
        // language=json
        """
        {
          "providerMessageId": "$providerMessageId",
          "eventType": "Complaint",
          "occurredAt": "$occurredAt",
          "eventId": "evt-postbox-${'$'}$providerMessageId-complaint",
          "mail": {
            "messageId": "$providerMessageId",
            "identityId": "ymq.test.identity-1",
            "timestamp": "$occurredAt"
          },
          "complaint": {
            "complainedRecipients": [{ "emailAddress": "$recipientEmail" }],
            "timestamp": "$occurredAt",
            "complaintFeedbackType": "abuse"
          }
        }
        """.trimIndent(),
    )

    fun delivery(
        providerMessageId: String = "postbox-msg-004",
        occurredAt: String = "2026-05-09T12:00:00Z",
    ): JsonNode = mapper.readTree(
        // language=json
        """
        {
          "providerMessageId": "$providerMessageId",
          "eventType": "Delivery",
          "occurredAt": "$occurredAt",
          "eventId": "evt-postbox-${'$'}$providerMessageId-delivery",
          "mail": {
            "messageId": "$providerMessageId",
            "identityId": "ymq.test.identity-1",
            "timestamp": "$occurredAt"
          },
          "delivery": {
            "timestamp": "$occurredAt",
            "processingTimeMillis": 850,
            "recipients": ["user@example.com"],
            "smtpResponse": "250 2.0.0 OK",
            "remoteMtaIp": "203.0.113.10"
          }
        }
        """.trimIndent(),
    )

    fun unsubscribe(
        providerMessageId: String = "postbox-msg-005",
        contactList: String = "rebook-reminders",
        occurredAt: String = "2026-05-09T12:00:00Z",
    ): JsonNode = mapper.readTree(
        // language=json
        """
        {
          "providerMessageId": "$providerMessageId",
          "eventType": "Unsubscribe",
          "occurredAt": "$occurredAt",
          "eventId": "evt-postbox-${'$'}$providerMessageId-unsubscribe",
          "mail": {
            "messageId": "$providerMessageId",
            "identityId": "ymq.test.identity-1",
            "timestamp": "$occurredAt"
          },
          "subscription": {
            "contactList": "$contactList",
            "timestamp": "$occurredAt",
            "source": "UnsubscribeHeader"
          }
        }
        """.trimIndent(),
    )

    fun deliveryDelay(
        providerMessageId: String = "postbox-msg-006",
        delayType: String = "GeneralFailure",
        occurredAt: String = "2026-05-09T12:00:00Z",
    ): JsonNode = mapper.readTree(
        // language=json
        """
        {
          "providerMessageId": "$providerMessageId",
          "eventType": "DeliveryDelay",
          "occurredAt": "$occurredAt",
          "eventId": "evt-postbox-${'$'}$providerMessageId-delaydelivery",
          "mail": {
            "messageId": "$providerMessageId",
            "identityId": "ymq.test.identity-1",
            "timestamp": "$occurredAt"
          },
          "deliveryDelay": {
            "timestamp": "$occurredAt",
            "delayType": "$delayType",
            "expirationTime": "2026-05-10T12:00:00Z",
            "delayedRecipients": [
              { "emailAddress": "user@example.com", "status": "4.4.7",
                "diagnosticCode": "smtp; 421 4.4.7 Greylisted, please retry" }
            ]
          }
        }
        """.trimIndent(),
    )

    fun send(
        providerMessageId: String = "postbox-msg-007",
        occurredAt: String = "2026-05-09T12:00:00Z",
    ): JsonNode = mapper.readTree(
        // language=json
        """
        {
          "providerMessageId": "$providerMessageId",
          "eventType": "Send",
          "occurredAt": "$occurredAt",
          "eventId": "evt-postbox-${'$'}$providerMessageId-send",
          "mail": {
            "messageId": "$providerMessageId",
            "identityId": "ymq.test.identity-1",
            "timestamp": "$occurredAt"
          }
        }
        """.trimIndent(),
    )
}
