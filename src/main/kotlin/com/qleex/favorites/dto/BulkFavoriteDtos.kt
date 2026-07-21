package com.qleex.favorites.dto

import jakarta.validation.constraints.Size
import java.util.UUID

/**
 * Request-size cap for `POST /api/v1/app/favorites/bulk`.
 *
 * Deliberately equal to `FavoriteService.MAX_FAVORITES` (and to the frontend's
 * `GUEST_FAVORITES_MAX`): an account cannot hold more than that, so a request
 * carrying more ids than the account could ever accept is by definition not a
 * legitimate merge. Above the cap the request is refused **whole** with 400 and
 * nothing is written — that is a malformed request, not a partial success, and
 * it is the layer that stops a hostile client from posting 10k ids and making
 * the server do 10k profile lookups before deciding it hates them.
 */
const val BULK_FAVORITES_MAX_IDS = 100

data class BulkAddFavoritesRequest(
    @field:Size(
        max = BULK_FAVORITES_MAX_IDS,
        message = "За один запрос можно передать не больше $BULK_FAVORITES_MAX_IDS мастеров",
    )
    val masterIds: List<UUID> = emptyList(),
)

/**
 * Why an id was not added. The split that matters to the caller is
 * **terminal vs transient**:
 *
 *  - [NOT_FOUND] is TERMINAL. There is no master profile with that id and there
 *    never will be (ids are UUIDs, not a reusable namespace). A client holding
 *    such an id must stop retrying it forever.
 *  - [NOT_AVAILABLE] is TRANSIENT. The master exists but is currently hidden
 *    (self-deactivated, PAUSED / BLOCKED / back to PENDING moderation, or the
 *    owning account is BANNED / SUSPENDED). Every one of those states is
 *    reversible, so the id is worth keeping and retrying — bounded by whatever
 *    TTL the caller's own storage applies.
 *  - [LIMIT_REACHED] is TRANSIENT. The account is at `MAX_FAVORITES`; the user
 *    can free a slot and the same id then succeeds.
 */
enum class BulkFavoriteRejectionReason {
    NOT_FOUND,
    NOT_AVAILABLE,
    LIMIT_REACHED,
}

data class BulkFavoriteRejection(
    val masterId: UUID,
    val reason: BulkFavoriteRejectionReason,
)

/**
 * Per-id verdicts for a bulk add. Always a 200 — a merge must not fail
 * wholesale because one master was deleted or banned.
 *
 * The three buckets are exhaustive and disjoint over the *de-duplicated*
 * request: every distinct requested id appears exactly once across
 * [added] + [skipped] + [rejected].
 *
 * Ids, not counts: the caller (the guest → account merge) clears its local
 * copy only for ids provably in the account afterwards — `added ∪ skipped` —
 * and counts cannot express that.
 */
data class BulkFavoritesResultDto(
    val added: List<UUID>,
    val skipped: List<UUID>,
    val rejected: List<BulkFavoriteRejection>,
)
