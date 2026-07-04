package com.qleex.notifications.push.transport

import java.io.IOException
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodySubscriber
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow

/**
 * Response body handler that caps the number of bytes read and aborts on overflow — defence in
 * depth against a pathological/compromised upstream streaming an unbounded body into the heap.
 *
 * The push provider hosts are fixed, TLS-validated and redirect-disabled, so this sits on top of the
 * real mitigations; but the JDK `HttpClient` has no built-in size cap (a `BodySubscriber` must
 * cancel its subscription if unwilling to keep consuming), so we wrap the standard string subscriber
 * with a byte-counting one. All provider responses (push results + OAuth tokens) are a few KB.
 */
object BoundedBody {
    /** Generous cap for the small JSON bodies these providers return. */
    const val DEFAULT_MAX_BYTES: Long = 64L * 1024

    fun ofString(maxBytes: Long = DEFAULT_MAX_BYTES): HttpResponse.BodyHandler<String> =
        HttpResponse.BodyHandler {
            LimitingBodySubscriber(HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8), maxBytes)
        }

    private class LimitingBodySubscriber(
        private val delegate: BodySubscriber<String>,
        private val maxBytes: Long,
    ) : BodySubscriber<String> {
        private var received = 0L
        private var subscription: Flow.Subscription? = null

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            delegate.onSubscribe(subscription)
        }

        override fun onNext(item: MutableList<ByteBuffer>) {
            received += item.sumOf { it.remaining().toLong() }
            if (received > maxBytes) {
                subscription?.cancel()
                delegate.onError(IOException("Response body exceeds $maxBytes bytes"))
                return
            }
            delegate.onNext(item)
        }

        override fun onError(throwable: Throwable) = delegate.onError(throwable)

        override fun onComplete() = delegate.onComplete()

        override fun getBody(): CompletionStage<String> = delegate.body
    }
}
