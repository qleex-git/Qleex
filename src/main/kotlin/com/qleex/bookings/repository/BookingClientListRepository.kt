package com.qleex.bookings.repository

import com.qleex.clientnotes.dto.MasterClientProjection
import com.qleex.clientnotes.enums.ClientSort
import org.springframework.data.domain.Page
import java.time.Instant
import java.util.UUID

/**
 * T0.1 — SQL-side CRM client list for the DERIVED-field paths (segment filter,
 * spend sort, rating sort). The plain JPQL `findActiveClientsByMaster*` queries
 * stay on the cheap SQL-paged route for name / last-visit sorts; this fragment
 * exists because those three need either a computed-segment predicate or an
 * aggregate / joined-column ORDER BY that can't be expressed as a single static
 * `@Query` with a count — and doing them in-memory truncated at a 2000-row cap.
 * Here filtering, sorting, and pagination all run in Postgres, so "top spenders"
 * / segment counts are correct at any client-base size.
 */
interface BookingClientListRepository {
    fun findClientListPage(
        masterId: UUID,
        tagId: UUID?,
        q: String?,
        qDigits: String?,
        segment: String?,
        lapsedCutoff: Instant,
        sort: ClientSort,
        page: Int,
        size: Int,
    ): Page<MasterClientProjection>
}
