package com.qleex.architecture.fixtures.query

import org.springframework.data.jpa.repository.Query

/**
 * False-positive guard for [com.qleex.architecture.NativeQueryQuoteBalanceTest].
 *
 * Every legal way a single quote shows up in this codebase's queries: an empty-string
 * literal (`''`), a doubled quote INSIDE a literal (SQL's own escape), a PostgreSQL
 * type cast on a quoted literal, and an apostrophe-free comment. All of them are
 * balanced — the gate must stay silent on this file.
 *
 * Same non-`Repository` rationale as [UnbalancedQuoteFixture].
 */
interface BalancedQuoteFixture {

    @Query(
        value = """
        SELECT b.id
        FROM bookings b
        -- No apostrophes in this comment, on purpose: the parser reads comments too.
        WHERE b.status <> 'CANCELLED'
          AND TRIM(COALESCE(b.client_request, '')) <> ''
          AND b.note <> 'it''s fine'
          AND tstzrange(b.starts_at, b.ends_at, '[)'::text) && :range
        """,
        nativeQuery = true,
    )
    fun everyLegalQuoteShape(): List<String>

    @Query("SELECT b FROM Booking b WHERE b.status <> 'CANCELLED'")
    fun singleLineJpql(): List<String>
}
