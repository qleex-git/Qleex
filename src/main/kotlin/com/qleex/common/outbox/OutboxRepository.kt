package com.qleex.common.outbox

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface OutboxRepository : JpaRepository<OutboxEvent, UUID> {

    /**
     * Fetch up to 100 unprocessed events with `FOR UPDATE SKIP LOCKED` —
     * concurrent OutboxProcessingService runs (multiple pods) get
     * disjoint batches without blocking each other.
     *
     * Without SKIP LOCKED two pods racing on the same SELECT both
     * read the same rows; both process; both write `processed_at`;
     * downstream handlers fire twice (e.g. two notification deliveries,
     * two T-Bank webhook dispatches). SKIP LOCKED makes each pod claim
     * its own slice — pod-A locks rows 1-100, pod-B sees those locked
     * and gets the next 100.
     *
     * Native query because Spring Data JPA's derived-name DSL doesn't
     * expose lock hints; even @Lock(PESSIMISTIC_WRITE) does not emit
     * `SKIP LOCKED`.
     *
     * Caller transaction must stay open until each event is processed;
     * locks are tx-scoped and release at COMMIT.
     */
    @Query(
        nativeQuery = true,
        value = """
            SELECT *
              FROM outbox_events
             WHERE processed_at IS NULL
             ORDER BY created_at ASC
             LIMIT 100
             FOR UPDATE SKIP LOCKED
        """,
    )
    fun findUnprocessedForUpdate(): List<OutboxEvent>
}
