'use strict';

// Yandex Cloud Function: triggered by the YDS data_streams stream Postbox
// writes events to. For every event in the batch, HMAC-sign with the shared
// webhook secret and POST to the backend's `/api/v1/webhooks/postbox` endpoint.
// The signing scheme matches Stripe / Postmark webhook conventions:
//
//   X-Postbox-Signature: t=<unix-seconds>,v1=<hex hmac sha256 of "{t}.{body}">
//
// PostboxWebhookSignatureVerifier on the backend validates the timestamp
// against a ±5-minute replay window before any state mutation. Any non-2xx
// response from the backend bubbles up so the Cloud Function runtime requeues
// the trigger invocation; the YDS stream's retention covers the redelivery.
//
// Trigger payload format (per yandex.cloud/en/docs/functions/concepts/trigger/
// data-streams-trigger):
//
//   { "messages": [ <postbox-event-json>, ... ] }
//
// Each message is the parsed JSON object Postbox wrote to the stream. No
// base64 envelope, no Kinesis Records wrapper — Yandex's data_streams trigger
// normalises that for the function handler.

const crypto = require('crypto');

const TARGET_URL = process.env.QLEEX_WEBHOOK_TARGET_URL;
const SECRET = process.env.QLEEX_WEBHOOK_SECRET;

if (!TARGET_URL || !SECRET) {
    // Crash loudly at cold start — better than silently dropping events at runtime.
    throw new Error(
        'Postbox bridge: QLEEX_WEBHOOK_TARGET_URL and QLEEX_WEBHOOK_SECRET must be set. ' +
        'Provisioned via Terraform module postbox/.'
    );
}

exports.handler = async (event, context) => {
    const messages = (event && Array.isArray(event.messages)) ? event.messages : [];
    if (messages.length === 0) {
        return { statusCode: 200, body: 'no messages' };
    }

    const results = [];
    for (const m of messages) {
        const postboxEvent = extractEvent(m);
        if (!postboxEvent) {
            results.push({ skipped: 'unparseable' });
            continue;
        }
        try {
            const status = await deliver(postboxEvent);
            results.push({ status, eventType: postboxEvent.eventType });
        } catch (err) {
            // Re-throw so the runtime requeues. Logging the error first gives ops
            // a breadcrumb without losing the event.
            console.error('postbox-bridge: deliver failed', {
                eventType: postboxEvent.eventType,
                providerMessageId: postboxEvent.providerMessageId,
                error: err && err.message,
            });
            throw err;
        }
    }
    return { statusCode: 200, processed: results.length, results };
};

function extractEvent(message) {
    if (!message || typeof message !== 'object') return null;

    // YDS trigger delivers each message as a parsed JSON object directly.
    // Postbox writes events with these field names; defensively support the
    // snake_case variants we've seen in upstream-format drift.
    const providerMessageId =
        message.providerMessageId ||
        message.provider_message_id ||
        message.messageId ||
        message.message_id ||
        '';
    const eventType = message.eventType || message.event_type || '';
    const occurredAt = message.occurredAt || message.occurred_at || message.timestamp || '';

    if (!providerMessageId || !eventType || !occurredAt) return null;

    // Spread comes FIRST so a message that already carries `providerMessageId` /
    // `eventType` / `occurredAt` keys with different values (upstream-format drift) does NOT
    // clobber the normalised values. The normalised three are the ones the backend reads to
    // build the dedup eventKey + correlate to NotificationDelivery.providerMessageId.
    return {
        ...message,
        providerMessageId,
        eventType,
        occurredAt,
    };
}

async function deliver(postboxEvent) {
    const body = JSON.stringify(postboxEvent);
    const t = Math.floor(Date.now() / 1000);
    const signature = sign(t, body);

    const response = await fetch(TARGET_URL, {
        method: 'POST',
        headers: {
            'Content-Type': 'application/json',
            'X-Postbox-Signature': `t=${t},v1=${signature}`,
            'User-Agent': `qleex-postbox-bridge/1.0 (${process.env.QLEEX_ENVIRONMENT || 'unknown'})`,
        },
        body,
    });

    // 204 No Content is the happy path (both fresh + duplicate look like this on the wire);
    // 401 + 400 are programmer errors; 5xx is transient.
    if (response.status === 204) return 204;
    if (response.status >= 200 && response.status < 300) return response.status;

    const text = await response.text();
    throw new Error(`backend returned ${response.status} ${response.statusText}: ${text.slice(0, 256)}`);
}

function sign(timestampSeconds, body) {
    return crypto
        .createHmac('sha256', SECRET)
        .update(`${timestampSeconds}.${body}`, 'utf8')
        .digest('hex');
}
