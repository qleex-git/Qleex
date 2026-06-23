package com.qleex.clientnotes

import com.qleex.auth.AccountContext
import com.qleex.common.exception.BusinessRuleException
import com.qleex.users.entity.User
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Shared creation of name-only STUB clients (off-platform clients with no phone / auth identity),
 * bounded by the per-master active-stub cap. Used by both [com.qleex.bookings.WalkInBookingService]
 * (a single name-only walk-in) and the client-base import (bulk). The stub has NO UserAuthIdentity →
 * cannot authenticate by construction; it is promotable later (add a phone) or mergeable.
 */
@Service
class StubClientFactory(
    private val userRepository: UserRepository,
    private val stubContactProperties: StubContactProperties,
    private val stubCreationRateLimiter: StubCreationRateLimiter,
    private val meterRegistry: MeterRegistry,
) {
    /**
     * Create a name-only STUB owned by [masterId], enforcing the per-master active-stub cap (anti-abuse:
     * the name-only path has no phone-uniqueness, so without a cap a master could create unbounded
     * `users`). [importBatchId] tags the stub when it comes from a client-import batch (for revert).
     * Within a bulk import the cap is enforced per call (the Nth create sees the N-1 already inserted in
     * the same transaction), so an over-cap batch aborts atomically.
     */
    fun createNameOnlyStub(masterId: UUID, name: String, importBatchId: UUID? = null): User {
        // Burst throttle on the INTERACTIVE walk-in path only (importBatchId == null). Bulk import is
        // exempt — it's a deliberate flag-gated preview→commit batch already bounded by the count cap.
        if (importBatchId == null && !stubCreationRateLimiter.tryAcquire(masterId)) {
            throw BusinessRuleException(
                "Слишком много клиентов без телефона за короткое время. Повторите через минуту.",
            )
        }
        val active = userRepository
            .countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId, ContactKind.STUB)
        if (active >= stubContactProperties.maxActiveStubsPerMaster) {
            throw BusinessRuleException(
                "Достигнут лимит клиентов без телефона (${stubContactProperties.maxActiveStubsPerMaster}). " +
                    "Добавьте телефон существующим или объедините дубли.",
            )
        }
        val stub = userRepository.save(
            User(
                role = Role.CLIENT,
                accountContext = AccountContext.CLIENT,
                name = name,
                contactKind = ContactKind.STUB,
                createdByMasterId = masterId,
                importBatchId = importBatchId,
            ),
        )
        meterRegistry.counter("clients.stub_created", "kind", "name_only").increment()
        return stub
    }
}
