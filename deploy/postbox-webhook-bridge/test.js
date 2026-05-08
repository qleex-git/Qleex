'use strict';

// Pin the contract the bridge relies on — extracted-event normalisation and
// HMAC signing. Run with `node --test test.js` — no Yandex SDK, no network.

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');

// Spy/stub fetch so the deliver path is exercisable without a network. Set
// before requiring index.js so the module sees the env vars.
process.env.QLEEX_WEBHOOK_TARGET_URL = 'https://api.qleex.test/api/v1/webhooks/postbox';
process.env.QLEEX_WEBHOOK_SECRET = 'shared-test-secret';
process.env.QLEEX_ENVIRONMENT = 'sandbox';

let lastFetchArgs = null;
let nextFetchResponse = null;
global.fetch = async (url, opts) => {
    lastFetchArgs = { url, opts };
    return nextFetchResponse;
};

const { handler } = require('./index.js');

test('handler — empty trigger payload returns 200 with no messages', async () => {
    const result = await handler({});
    assert.equal(result.statusCode, 200);
});

test('handler — well-formed trigger event signs body + POSTs to backend', async () => {
    nextFetchResponse = new Response(null, { status: 204 });
    lastFetchArgs = null;

    const result = await handler({
        messages: [{
            details: {
                message: {
                    providerMessageId: '<msg-1@qleex.com>',
                    eventType: 'Bounce',
                    occurredAt: '2026-05-09T12:00:00Z',
                    reason: 'recipient mailbox unavailable',
                },
            },
        }],
    });

    assert.equal(result.statusCode, 200);
    assert.equal(result.processed, 1);
    assert.equal(lastFetchArgs.opts.method, 'POST');
    assert.match(
        lastFetchArgs.opts.headers['X-Postbox-Signature'],
        /^t=\d+,v1=[0-9a-f]{64}$/,
    );

    // Decode and re-verify the HMAC like the backend does to prove the wire
    // format is what PostboxWebhookSignatureVerifier expects.
    const sig = lastFetchArgs.opts.headers['X-Postbox-Signature'];
    const t = parseInt(sig.match(/t=(\d+)/)[1], 10);
    const v1 = sig.match(/v1=([0-9a-f]+)/)[1];
    const expected = crypto
        .createHmac('sha256', process.env.QLEEX_WEBHOOK_SECRET)
        .update(`${t}.${lastFetchArgs.opts.body}`, 'utf8')
        .digest('hex');
    assert.equal(v1, expected);
});

test('handler — legacy snake_case fields (provider_message_id) pass through', async () => {
    nextFetchResponse = new Response(null, { status: 204 });
    const result = await handler({
        messages: [{
            details: {
                message: {
                    provider_message_id: '<msg-2@qleex.com>',
                    event_type: 'Delivery',
                    occurred_at: '2026-05-09T12:01:00Z',
                },
            },
        }],
    });
    assert.equal(result.processed, 1);
    const body = JSON.parse(lastFetchArgs.opts.body);
    assert.equal(body.providerMessageId, '<msg-2@qleex.com>');
    assert.equal(body.eventType, 'Delivery');
});

test('handler — message missing required fields is skipped, NOT thrown', async () => {
    nextFetchResponse = new Response(null, { status: 204 });
    const result = await handler({
        messages: [{ details: { message: { foo: 'bar' } } }],
    });
    assert.equal(result.processed, 1);
    assert.deepEqual(result.results, [{ skipped: 'unparseable' }]);
});

test('handler — non-2xx backend response throws so trigger requeues', async () => {
    nextFetchResponse = new Response('signature mismatch', { status: 401 });
    await assert.rejects(
        handler({
            messages: [{
                details: {
                    message: {
                        providerMessageId: '<msg-3@qleex.com>',
                        eventType: 'Open',
                        occurredAt: '2026-05-09T12:02:00Z',
                    },
                },
            }],
        }),
        /backend returned 401/,
    );
});
