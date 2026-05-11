package com.qleex.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor

/**
 * Включает поддержку @Async.
 * С spring.threads.virtual.enabled=true Spring Boot автоматически
 * настраивает дефолтный AsyncTaskExecutor на virtual threads.
 *
 * F16: дополнительный bounded executor `auditExecutor` для AuditService.
 * Hash-chain advisory lock в audit_events_hash_chain_fn() сериализует все
 * INSERT'ы на DB-уровне. Если @Async здесь использует unbounded virtual-
 * thread pool, под burst auth-events каждый ждущий поток держит DB
 * connection — пул HikariCP насыщается за секунды и легитимные не-audit
 * запросы начинают получать connection-timeout. Bounded pool с
 * CALLER_RUNS rejection даёт обратный давление на caller вместо drop.
 */
@Configuration
@EnableAsync
class AsyncConfig {

    /**
     * Audit executor: 4 core / 8 max threads, queue 1000, CALLER_RUNS rejection.
     *
     * Sizing rationale:
     *  - 4 core threads × ~50ms per insert (advisory lock + chain hash) ≈ 80
     *    audits/sec sustained — well above typical event rate.
     *  - 8 max threads cap concurrent connection holders to a small fraction
     *    of the HikariCP default (10) so other tx surfaces always have headroom.
     *  - 1000-slot queue absorbs ~12s of bursts at peak rate before fall-back.
     *  - CALLER_RUNS — when the queue is full, the calling request thread
     *    runs the audit save inline, providing back-pressure instead of
     *    dropping security-critical audit events.
     */
    @Bean(name = ["auditExecutor"])
    fun auditExecutor(): Executor = ThreadPoolTaskExecutor().apply {
        corePoolSize = 4
        maxPoolSize = 8
        queueCapacity = 1000
        setThreadNamePrefix("audit-")
        setRejectedExecutionHandler(ThreadPoolExecutor.CallerRunsPolicy())
        // Critical: under shutdown, drain the queue so pending audit events
        // commit before JVM exits. Audit loss on shutdown breaks the
        // forensic guarantee.
        setWaitForTasksToCompleteOnShutdown(true)
        setAwaitTerminationSeconds(30)
        initialize()
    }

    /**
     * Verification executor: 1 core / 2 max threads, queue 200, CALLER_RUNS rejection.
     *
     * Sizing rationale:
     *  - ФНС НПД endpoint statusnpd.nalog.ru is rate-limited to **2 requests
     *    per minute per IP** (statement from FNS spec). DaData (future Phase B)
     *    has 30 rps. Both are vastly more permissive than our likely signup
     *    rate, but we still want bounded concurrency to prevent burst → 429s.
     *  - 1 core / 2 max keeps verification serial-ish; combined with the
     *    retry scheduler's 15-min cadence and exponential backoff on
     *    TransientFailure, we naturally stay under ФНС's bucket.
     *  - 200-slot queue absorbs registration bursts (e.g. promo campaign).
     *  - CALLER_RUNS — fallback to inline execution if queue full; the
     *    @Async caller (MasterTaxStatusService.declareTaxStatus) becomes
     *    synchronous in extreme cases, which is acceptable.
     */
    @Bean(name = ["verificationExecutor"])
    fun verificationExecutor(): Executor = ThreadPoolTaskExecutor().apply {
        corePoolSize = 1
        maxPoolSize = 2
        queueCapacity = 200
        setThreadNamePrefix("inn-verify-")
        setRejectedExecutionHandler(ThreadPoolExecutor.CallerRunsPolicy())
        setWaitForTasksToCompleteOnShutdown(true)
        setAwaitTerminationSeconds(30)
        initialize()
    }
}
