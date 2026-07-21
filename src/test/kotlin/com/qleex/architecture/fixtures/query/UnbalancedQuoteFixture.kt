package com.qleex.architecture.fixtures.query

import org.springframework.data.jpa.repository.Query

/**
 * Anti-decorative fixture for [com.qleex.architecture.NativeQueryQuoteBalanceTest].
 *
 * Holds the VERBATIM pre-fix fragment that took the application down on `master`
 * (`0fff8529`): three possessive apostrophes inside `--` comments of the native
 * `searchMasters` query. Spring Data runs its parameter-binding parser over the whole
 * query string and does not skip SQL comments, so the odd quote count opened a phantom
 * string literal and `MasterProfileRepository` failed to build →
 * `QueryCreationException` → the context never started.
 *
 * Deliberately NOT a `Repository` sub-interface: Spring Data only instantiates those, so
 * this file can carry a query that is known-broken without breaking any test context.
 * Nothing calls these methods — the gate reads the SOURCE of this file.
 */
interface UnbalancedQuoteFixture {

    @Query(
        value = """
        SELECT
            mp.id AS "id",
            mp.timezone AS "timezone",
            mp.buffer_minutes AS "bufferMinutes",
            -- «Шаг записи»: the catalog availability probe MUST run the same grid the
            -- master's own /slots does, else a finer default grid finds candidate starts
            -- that do not exist on the master's real grid → "free today" in the catalog,
            -- nothing bookable on the profile. Same table, no extra join/row.
            mp.slot_step_minutes AS "slotStepMinutes",
            -- «Тип слотов»: same reason as the step above — the probe must enumerate the
            -- master's real candidate starts, not the engine default set.
            mp.slot_type AS "slotType"
        FROM master_profiles mp
        WHERE mp.is_active = true
        """,
        nativeQuery = true,
    )
    fun brokenByApostrophesInsideComments(): List<String>
}
