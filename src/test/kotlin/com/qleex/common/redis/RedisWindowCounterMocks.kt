package com.qleex.common.redis

import org.mockito.Mockito
import org.mockito.kotlin.any
import org.mockito.kotlin.anyVararg
import org.mockito.kotlin.eq
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.stubbing.Answer
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import java.time.Duration

/**
 * Stubs [incrementInWindow] on a MOCKED template. [answer] receives the key and the
 * window and returns the counter value (or throws to simulate Redis being down).
 * [lenient] for tests under strict stubs where not every case reaches the counter.
 */
fun StringRedisTemplate.stubIncrementInWindow(
    lenient: Boolean = false,
    answer: (key: String, window: Duration) -> Long,
) {
    val stubAnswer = Answer<Long> { inv ->
        val key = inv.getArgument<List<String>>(1).single()
        val window = Duration.ofMillis(inv.getArgument<Any>(2).toString().toLong())
        answer(key, window)
    }
    val stubber = if (lenient) Mockito.lenient().doAnswer(stubAnswer) else Mockito.doAnswer(stubAnswer)
    stubber.`when`(this).execute(any<RedisScript<Long>>(), any<List<String>>(), anyVararg<Any>())
}

/** Verifies [incrementInWindow] was called for [key] with [window]. */
fun StringRedisTemplate.verifyIncrementInWindow(key: String, window: Duration, count: Int = 1) {
    verify(this, times(count)).execute(any<RedisScript<Long>>(), eq(listOf(key)), eq(window.toMillis().toString()))
}
