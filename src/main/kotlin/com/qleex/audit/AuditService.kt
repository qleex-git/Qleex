package com.qleex.audit

import org.springframework.context.ApplicationEventPublisher
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.event.TransactionPhase
import org.springframework.transaction.event.TransactionalEventListener
import java.util.UUID

/**
 * Append-only audit log writer.
 *
 * Publishes [AuditEventRecord] application events; the actual DB write happens
 * asynchronously in [AuditEventWriter] via `@TransactionalEventListener` with
 * phase `AFTER_COMPLETION` (fires on both commit AND rollback). Three reasons:
 *
 * 1. **FK consistency on success path** — when audit is logged inside a
 *    `@Transactional` that just created the actor row (e.g. OTP_VERIFIED on
 *    first-time login), a naïve `@Async` write races with the parent commit.
 *    The async thread starts its own transaction that doesn't see the
 *    uncommitted user → FK `audit_events_actor_id_fkey` violation → audit
 *    lost. The phase deferral guarantees the parent has settled first.
 *
 * 2. **Failure audits must survive rollback** — actions like OTP_VERIFY_FAILED
 *    are logged inside `@Transactional verifyPhoneOtp` immediately before
 *    `throw BadCredentialsException`, which rolls back the parent. With
 *    `AFTER_COMMIT` the listener silently drops the audit on rollback —
 *    that's a security regression: failed-login attempts vanish from the
 *    log. `AFTER_COMPLETION` fires regardless of commit/rollback. Failure
 *    audits in our codebase don't reference newly-created-then-rolled-back
 *    rows (actor_id is null or refers to a pre-existing user), so FK is
 *    safe on the rollback branch as well.
 *
 * 3. **Caller back-pressure** — the listener carries `@Async("auditExecutor")`
 *    so the bounded executor (4/8/1000, CALLER_RUNS) still applies; we only
 *    move the dispatch point to a safe moment.
 *
 * `fallbackExecution = true` on the listener means audits emitted from code
 * that runs OUTSIDE a transaction (admin REPL, scheduler ticks) still fire —
 * same effective behavior as the previous direct-`@Async` call.
 */
@Service
class AuditService(
    private val publisher: ApplicationEventPublisher,
) {
    fun log(
        action: String,
        actorId: UUID? = null,
        entityType: String? = null,
        entityId: String? = null,
        metadata: String? = null,
        ipAddress: String? = null,
        userAgent: String? = null,
        reason: String? = null,
        requestId: String? = null,
    ) {
        publisher.publishEvent(
            AuditEventRecord(
                action = action,
                actorId = actorId,
                entityType = entityType,
                entityId = entityId,
                metadata = metadata,
                ipAddress = ipAddress,
                userAgent = userAgent,
                reason = reason,
                requestId = requestId,
            ),
        )
    }
}

/**
 * Internal record carrying audit-log fields between [AuditService.log]
 * (publisher) and [AuditEventWriter.handle] (subscriber). Not intended
 * for external use — keep payload changes confined to this package.
 */
data class AuditEventRecord(
    val action: String,
    val actorId: UUID?,
    val entityType: String?,
    val entityId: String?,
    val metadata: String?,
    val ipAddress: String?,
    val userAgent: String?,
    val reason: String?,
    val requestId: String?,
)

@Component
class AuditEventWriter(
    private val auditRepository: AuditRepository,
) {
    /**
     * Async + after-commit. F16: routed through the bounded `auditExecutor`
     * (see AsyncConfig). The hash-chain advisory lock serialises INSERTs at
     * the DB level; the bounded executor + CALLER_RUNS rejection prevents
     * JVM-side queue blow-up + HikariCP saturation.
     */
    @Async("auditExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION, fallbackExecution = true)
    fun handle(record: AuditEventRecord) {
        auditRepository.save(
            AuditEvent(
                actorId = record.actorId,
                action = record.action,
                entityType = record.entityType,
                entityId = record.entityId,
                metadata = record.metadata,
                ipAddress = record.ipAddress,
                userAgent = record.userAgent,
                reason = record.reason,
                requestId = record.requestId,
            ),
        )
    }
}
