'use strict';

// Yandex Cloud Function: read a batch of Postbox events from a Logging trigger,
// HMAC-sign each event with the shared webhook secret, and POST them to the
// backend's `/api/v1/webhooks/postbox` endpoint. The signing scheme is the
// same wire format the Stripe and Postmark webhook ecosystems use:
//
//   X-Postbox-Signature: t=<unix-seconds>,v1=<hex hmac sha256 of "{t}.{body}">
//
// PostboxWebhookSignatureVerifier on the backend validates the timestamp against
// a 5-minute replay window before any state mutation. Any non-2xx response from
// the backend bubbles up so the Cloud Function runtime requeues the trigger
// invocation — Postbox's own ≤7-day Logging retention covers the redelivery.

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

/**
 * Trigger payload shape (per Cloud Logging trigger docs):
 *   { messages: [{ details: { message: { ... }, resource: {...}, ... } }, ...] }
 *
 * Each `details.message` is the actual Postbox event — fields vary by type but
 * always include providerMessageId, eventType, occurredAt.
 */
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

function extractEvent(triggerMessage) {
    // Cloud Logging trigger nests the payload under details.message; legacy
    // shape exposed it under jsonPayload. Try both for forward-compat.
    const details = triggerMessage && triggerMessage.details;
    if (!details) return null;
    const raw = details.message || details.jsonPayload || details;
    if (!raw || typeof raw !== 'object') return null;

    // Postbox emits camelCase fields. Normalise the common variants we've seen.
    const providerMessageId =
        raw.providerMessageId || raw.provider_message_id || raw.messageId || raw.message_id || '';
    const eventType = raw.eventType || raw.event_type || '';
    const occurredAt = raw.occurredAt || raw.occurred_at || raw.timestamp || details.timestamp;

    if (!providerMessageId || !eventType || !occurredAt) return null;

    return {
        providerMessageId,
        eventType,
        occurredAt,
        // Pass through any extra fields (reason, recipient, …) the backend handlers may want.
        ...raw,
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
