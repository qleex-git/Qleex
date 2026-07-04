package com.qleex.notifications.push.transport

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow

class BoundedBodyTest {
    private fun responseInfo() = object : HttpResponse.ResponseInfo {
        override fun statusCode() = 200
        override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap<String, List<String>>()) { _, _ -> true }
        override fun version() = HttpClient.Version.HTTP_2
    }

    private class RecordingSubscription : Flow.Subscription {
        var cancelled = false
        override fun request(n: Long) {}
        override fun cancel() {
            cancelled = true
        }
    }

    @Test
    fun `reads a body within the limit`() {
        val subscriber = BoundedBody.ofString(maxBytes = 100).apply(responseInfo())
        subscriber.onSubscribe(RecordingSubscription())
        subscriber.onNext(mutableListOf(ByteBuffer.wrap("hello".toByteArray())))
        subscriber.onComplete()

        assertEquals("hello", subscriber.body.toCompletableFuture().get())
    }

    @Test
    fun `aborts and cancels the subscription when the body exceeds the limit`() {
        val subscriber = BoundedBody.ofString(maxBytes = 4).apply(responseInfo())
        val subscription = RecordingSubscription()
        subscriber.onSubscribe(subscription)
        subscriber.onNext(mutableListOf(ByteBuffer.wrap("toolong".toByteArray()))) // 7 bytes > 4

        assertTrue(subscription.cancelled, "subscription must be cancelled on overflow")
        assertThrows<ExecutionException> { subscriber.body.toCompletableFuture().get() }
    }
}
