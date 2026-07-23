package com.qleex.masters.repository

import com.qleex.masters.entity.MasterProfile
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.EntityGraph
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

interface MasterProfileRepository : JpaRepository<MasterProfile, UUID> {
    fun findByUserId(userId: UUID): MasterProfile?

    /** Admin address-verification queue — backed by the partial index from V8. */
    fun findAllByAddressVerification(
        status: com.qleex.masters.enums.AddressVerificationStatus,
        pageable: Pageable,
    ): Page<MasterProfile>

    /** Geocode-backfill candidates: a typed address but no coordinates yet. */
    @Query(
        """
        SELECT m FROM MasterProfile m
        WHERE m.latitude IS NULL
          AND m.address IS NOT NULL AND length(trim(m.address)) > 0
          AND m.isActive = true
        """,
    )
    fun findCoordlessWithAddress(pageable: Pageable): List<MasterProfile>

    @Query(
        """
        SELECT count(m) FROM MasterProfile m
        WHERE m.latitude IS NULL
          AND m.address IS NOT NULL AND length(trim(m.address)) > 0
          AND m.isActive = true
        """,
    )
    fun countCoordlessWithAddress(): Long

    /**
     * T-7 promo expiry reminder window: masters whose 0%-fee promo ends in the
     * provided `[from, to]` interval and who haven't yet been reminded
     * (`fee_promotion_t7_sent_at IS NULL`). Backed by
     * `idx_master_profiles_active_promotion`.
     *
     * `JOIN FETCH m.user` eagerly loads the User association so the scheduler
     * can read `user.id` and `user.telegramMasterChatId` without re-opening a
     * Hibernate session — the per-master delivery loop runs in its own short
     * `TransactionTemplate.execute { ... }` blocks, NOT under one umbrella
     * transaction, so a lazy proxy on a detached entity would otherwise throw
     * LazyInitializationException at the first dispatch.
     */
    @Query(
        """
        SELECT m FROM MasterProfile m
        JOIN FETCH m.user
        WHERE m.feePromotionEndsAt IS NOT NULL
          AND m.feePromotionEndsAt BETWEEN :from AND :to
          AND m.feePromotionT7SentAt IS NULL
          AND m.isActive = true
        """,
    )
    fun findPromoEndingInWindow(
        @Param("from") from: Instant,
        @Param("to") to: Instant,
    ): List<MasterProfile>

    fun findAllByIsActiveTrue(): List<MasterProfile>

    // Eagerly loads `user` to avoid N+1 in batch loops (SitemapService, AdminLocationQualityService).
    @EntityGraph(attributePaths = ["user"])
    fun findAllByIsActiveTrue(pageable: Pageable): Page<MasterProfile>

    // V23 — moderation-aware variant for public read paths (sitemap). Only
    // APPROVED profiles surface; PENDING/REJECTED/BLOCKED never leak.
    @EntityGraph(attributePaths = ["user"])
    fun findAllByIsActiveTrueAndModerationStatus(
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
        pageable: Pageable,
    ): Page<MasterProfile>
    fun findAllByIsActiveTrueAndCityIgnoreCase(city: String): List<MasterProfile>

    // V23 — moderation-aware city listing for the public "masters in {city}" count.
    fun findAllByIsActiveTrueAndCityIgnoreCaseAndModerationStatus(
        city: String,
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
    ): List<MasterProfile>

    // Account-status-aware public city count (matches MasterVisibilityPolicy /
    // searchMasters: a banned / suspended / pending-deletion / deleted account is
    // NOT counted). `User_Status` navigates the user association explicitly.
    fun countByIsActiveTrueAndCityIgnoreCaseAndModerationStatusAndUser_Status(
        city: String,
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
        userStatus: com.qleex.users.enums.UserStatus,
    ): Long

    /**
     * V42 — masters whose ИНН has been declared (column not null) but never
     * verified, and either (a) never attempted, or (b) attempted but next
     * retry slot reached. Bounded by attempts < 10 — past that it's
     * permanent failure, admin must intervene.
     *
     * Used by [com.qleex.fns.InnVerificationRetryScheduler]. Pageable LIMIT
     * caps the per-tick batch so we don't hit ФНС rate limits.
     */
    @Query(
        """
        SELECT m FROM MasterProfile m
        WHERE m.inn IS NOT NULL
          AND m.innVerifiedAt IS NULL
          AND m.innVerifyAttempts < 10
          AND (m.innVerifyNextAttemptAt IS NULL OR m.innVerifyNextAttemptAt <= :now)
        ORDER BY m.taxStatusDeclaredAt ASC NULLS LAST
        """,
    )
    fun findPendingInnVerification(
        @Param("now") now: Instant,
        pageable: Pageable,
    ): List<MasterProfile>
    fun countBySalonId(salonId: UUID): Int
    fun countByIsActiveTrueAndCityIgnoreCase(city: String): Long

    // V23 — moderation-aware public city count.
    fun countByIsActiveTrueAndCityIgnoreCaseAndModerationStatus(
        city: String,
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
    ): Long
    fun findBySlug(slug: String): MasterProfile?
    fun existsBySlug(slug: String): Boolean
    fun findAllByUserIdIn(userIds: Collection<UUID>): List<MasterProfile>

    /**
     * Profiles by id with the owning `User` eagerly joined.
     *
     * `findAllById` + [com.qleex.masters.MasterVisibilityPolicy] would touch
     * `profile.user.status` for every row and degenerate into N lazy loads —
     * exactly what the bulk-favourites endpoint exists to avoid. One query.
     */
    @Query("SELECT m FROM MasterProfile m JOIN FETCH m.user WHERE m.id IN :ids")
    fun findAllByIdInWithUser(@Param("ids") ids: Collection<UUID>): List<MasterProfile>

    @Modifying
    @Query(
        "UPDATE master_profiles SET last_active_at = NOW() WHERE user_id = :userId AND (last_active_at IS NULL OR last_active_at < NOW() - INTERVAL '5 minutes')",
        nativeQuery = true,
    )
    fun updateLastActiveIfStale(@Param("userId") userId: UUID): Int

    @Modifying
    @Query("UPDATE MasterProfile m SET m.favoritesCount = m.favoritesCount + 1 WHERE m.id = :masterId")
    fun incrementFavoritesCount(@Param("masterId") masterId: UUID): Int

    @Modifying
    @Query("UPDATE MasterProfile m SET m.favoritesCount = GREATEST(m.favoritesCount - 1, 0) WHERE m.id = :masterId")
    fun decrementFavoritesCount(@Param("masterId") masterId: UUID): Int

    /** Scoped 2-column write for the chat-response metric (avoids dirty-flushing the whole profile row). */
    @Modifying
    @Query("UPDATE MasterProfile m SET m.chatResponseAvgMinutes = :avg, m.chatResponseCount = :count WHERE m.id = :masterId")
    fun updateChatResponseStats(@Param("masterId") masterId: UUID, @Param("avg") avg: Double, @Param("count") count: Int): Int

    @Modifying
    @Query(
        value = """
        UPDATE master_profiles mp
        SET favorites_count = (SELECT COUNT(*) FROM favorites f WHERE f.master_id = mp.id)
        """,
        nativeQuery = true,
    )
    fun reconcileFavoritesCount(): Int

    /**
     * B1 — refresh the denormalized rolling-30d COMPLETED-visit count. Delta-write:
     * touches ONLY masters whose count changed (`IS DISTINCT FROM`), so an hourly run
     * over a mostly-static table doesn't rewrite every row (autovacuum churn / bloat).
     * COMPLETED-only, bounded both sides — never counts future CONFIRMED bookings.
     * `@Transactional` on the repo method: the only caller is a scheduler whose own
     * tx is defeated by self-invocation (same pattern as WaitlistEntryRepository).
     */
    @Transactional
    @Modifying
    @Query(
        value = """
        UPDATE master_profiles mp
        SET bookings_30d_count = sub.cnt
        FROM (
            SELECT bk.master_id, COUNT(*)::INTEGER AS cnt
            FROM bookings bk
            WHERE bk.status = 'COMPLETED'
              AND bk.completed_at > NOW() - INTERVAL '30 days'
              AND bk.completed_at <= NOW()
            GROUP BY bk.master_id
        ) sub
        WHERE mp.id = sub.master_id
          AND mp.bookings_30d_count IS DISTINCT FROM sub.cnt
        """,
        nativeQuery = true,
    )
    fun refreshBookings30dCounts(): Int

    /**
     * Companion to [refreshBookings30dCounts]: zero out masters who dropped out of the
     * window (the UPDATE...FROM above only touches masters with ≥1 row in the subquery).
     * Touches ONLY currently-nonzero rows that no longer have any qualifying booking.
     */
    @Transactional
    @Modifying
    @Query(
        value = """
        UPDATE master_profiles mp
        SET bookings_30d_count = 0
        WHERE mp.bookings_30d_count > 0
          AND NOT EXISTS (
              SELECT 1 FROM bookings bk
              WHERE bk.master_id = mp.id
                AND bk.status = 'COMPLETED'
                AND bk.completed_at > NOW() - INTERVAL '30 days'
                AND bk.completed_at <= NOW()
          )
        """,
        nativeQuery = true,
    )
    fun zeroStaleBookings30dCounts(): Int

    /**
     * B-BE-H2 / B1 — atomic refresh of the denormalized rating cache.
     *
     * Bypasses Hibernate's @Version optimistic-lock check by going through a
     * native UPDATE: two concurrent reviewers on the same master would otherwise
     * load `master.version`, both call `save()`, and the loser hit
     * `OptimisticLockException` → 500 + rolled-back review insert. The SQL
     * UPDATE is atomic at the row level — last writer wins on the value AND
     * the @Version row is left untouched, so neither reviewer's review-save
     * fails its own version check.
     *
     * The persistence-context cache is intentionally NOT cleared
     * (`clearAutomatically = false`) — within the same @Transactional we don't
     * read `master.avgRating` after the refresh, so the stale-in-memory value
     * is irrelevant. The next session that loads MasterProfile sees the fresh
     * row from the DB.
     */
    @Modifying
    @Query(
        value = """
        UPDATE master_profiles
           SET avg_rating = (
                 SELECT AVG(r.rating)::NUMERIC(3, 2)
                   FROM reviews r
                  WHERE r.master_id = :masterId
                    AND r.moderation_status = 'APPROVED'
               ),
               review_count = (
                 SELECT COUNT(*)::INTEGER
                   FROM reviews r
                  WHERE r.master_id = :masterId
                    AND r.moderation_status = 'APPROVED'
               )
         WHERE id = :masterId
        """,
        nativeQuery = true,
    )
    fun refreshRatingCache(@Param("masterId") masterId: UUID): Int

    @Query(
        value = """
        SELECT
            mp.id,
            mp.display_name AS "displayName",
            mp.avatar_url AS "avatarUrl",
            mp.bio,
            mp.city,
            mp.is_featured AS "isFeatured",
            mp.salon_id AS "salonId",
            s.name AS "salonName",
            -- DB-review M4: read denormalized V35 columns (refreshed by
            -- ReviewService.refreshRatingCache) instead of a LATERAL
            -- aggregate. Saves ~1 reviews-table scan per result row.
            COALESCE(mp.avg_rating, 0) AS "avgRating",
            COALESCE(mp.review_count, 0) AS "reviewCount",
            COALESCE(b.booking_count, 0) AS "bookingCount",
            mp.slug,
            mp.vacation_start AS "vacationStart",
            mp.vacation_end AS "vacationEnd",
            mp.favorites_count AS "favoritesCount",
            mp.timezone AS "timezone",
            mp.buffer_minutes AS "bufferMinutes",
            -- NO APOSTROPHES IN THIS QUERY, EVEN INSIDE `--` COMMENTS. Spring Data JPA
            -- runs PreprocessedQuery.ParameterBindingParser over the whole string and it
            -- does NOT skip SQL comments: an odd number of single-quote characters opens
            -- a phantom string literal and the repository bean fails to build at startup
            -- (IllegalArgumentException "The string <...>"). Three possessive forms of
            -- the word master once took the whole app down while every unit test stayed
            -- green — the context-loading tests live in the separate integrationTest set.
            --
            -- «Шаг записи»: the catalog availability probe MUST run the same grid that the
            -- own /slots endpoint of that master does, else a finer default grid finds
            -- candidate starts that do not exist on the real grid of the master → "free
            -- today" in the catalog, nothing bookable on the profile. Same table, no
            -- extra join, no extra row.
            mp.slot_step_minutes AS "slotStepMinutes",
            -- «Тип слотов»: same reason as the step above — the probe must enumerate the
            -- real candidate starts of that master, not the engine default set.
            mp.slot_type AS "slotType",
            mp.avg_response_minutes AS "avgResponseMinutes",
            mp.chat_response_avg_minutes AS "chatResponseAvgMinutes",
            mp.chat_response_count AS "chatResponseCount",
            mp.last_active_at AS "lastActiveAt",
            mp.created_at AS "createdAt",
            mp.profile_type AS "profileType",
            mp.working_since AS "workingSince",
            mp.bookings_30d_count AS "bookings30dCount",
            (mp.inn_verified_at IS NOT NULL) AS "innVerified",
            mp.precision_level AS "precisionLevel",
            mp.short_address AS "shortAddress",
            mp.landmark AS "landmark",
            mp.user_id AS "userId",
            mp.latitude AS "latitude",
            mp.longitude AS "longitude",
            CASE WHEN CAST(:lat AS DOUBLE PRECISION) IS NOT NULL AND mp.location IS NOT NULL THEN
              ST_Distance(mp.location, ST_SetSRID(ST_MakePoint(CAST(:lng AS DOUBLE PRECISION), CAST(:lat AS DOUBLE PRECISION)), 4326)::geography)
            ELSE NULL END AS "distanceMeters",
            -- Tiered (avito-style) rank for the q+category chip mode. CASE
            -- branches are evaluated in order, so the :tiered = false guard
            -- short-circuits before any :query usage outside tiered mode.
            CASE
              WHEN :tiered = false THEN 0
              WHEN (:city IS NULL OR LOWER(mp.city) = LOWER(CAST(:city AS TEXT)))
                   AND (
                     mp.display_name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '!'
                     OR EXISTS (
                         SELECT 1 FROM master_services msq
                         WHERE msq.master_id = mp.id
                           AND msq.is_active = true
                           AND msq.name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '!'
                     )
                   ) THEN 1
              WHEN (:city IS NULL OR LOWER(mp.city) = LOWER(CAST(:city AS TEXT))) THEN 2
              ELSE 3
            END AS "matchTier"
        FROM master_profiles mp
        -- A banned / suspended / pending-deletion / deleted account MUST vanish from
        -- the public catalog. The detail read (isMasterPubliclyVisible) already gates
        -- on user.status; the list must agree or the two disagree (list shows the
        -- master, the detail page 404s). INNER JOIN so a row with no live user is
        -- excluded outright. NOTE keep this comment free of quote and qmark chars.
        JOIN users u ON u.id = mp.user_id
        LEFT JOIN salons s ON s.id = mp.salon_id
        -- booking_count is a rolling 30-day window; V35 denorm covers
        -- avg/count of all reviews but not this. Keep the LATERAL.
        -- NOTE: avoid apostrophes here. Spring Data 4 ValueExpressionQueryRewriter
        -- does not skip SQL line comments and counts every quote as a quoted-range
        -- delimiter, breaking on an odd count.
        LEFT JOIN LATERAL (
            SELECT COUNT(*)::BIGINT AS booking_count
            FROM bookings bk
            WHERE bk.master_id = mp.id
              AND bk.status IN ('COMPLETED', 'CONFIRMED')
              AND bk.created_at > NOW() - INTERVAL '30 days'
        ) b ON true
        WHERE mp.is_active = true
          -- Account-level gate: only an ACTIVE user surfaces. Ban / suspend /
          -- pending-deletion / deleted all remove the master from the catalog,
          -- matching isMasterPubliclyVisible on the detail path.
          AND u.status = 'ACTIVE'
          -- V23 — only APPROVED profiles are publicly visible. PENDING/REJECTED/
          -- BLOCKED/PAUSED never leak into the catalog. Hardcoded (not flag-gated):
          -- the visibility rule is independent of the create-time moderation flag.
          AND mp.moderation_status = 'APPROVED'
          -- V41 — masters without a declared tax status are hidden from the public
          -- catalog ONLY when the policy requires it (ЗоЗПП ст.10 — клиент должен
          -- видеть налоговую форму до бронирования). Gated on :requireTax
          -- (app.masters.catalog.require-tax-declaration) — false during the
          -- offline-settlement era so new masters are visible without tax.
          AND (:requireTax = false OR mp.tax_status != 'NOT_SET')
          -- Specialization tag filter (GIN-indexed). Uses the jsonb_exists FUNCTION
          -- form deliberately: the equivalent jsonb-key operator collides with Spring
          -- positional params. NOTE keep this comment free of quote and qmark chars
          -- (the ValueExpression rewriter does not skip SQL comments).
          AND (:specialization IS NULL OR jsonb_exists(mp.specialization_tags, CAST(:specialization AS TEXT)))
          -- In tiered mode the city is a RANKING dimension (see matchTier),
          -- not a filter — other-city masters surface as tier 3.
          AND (:tiered = true OR :city IS NULL OR LOWER(mp.city) = LOWER(CAST(:city AS TEXT)))
          AND (CAST(:salonId AS UUID) IS NULL OR mp.salon_id = CAST(:salonId AS UUID))
          AND (
              :tiered = true
              OR :query IS NULL
              OR mp.display_name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '!'
              OR EXISTS (
                  SELECT 1 FROM master_services ms
                  WHERE ms.master_id = mp.id
                    AND ms.is_active = true
                    AND ms.name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '!'
              )
          )
          AND (
              :tiered = true
              OR :category IS NULL
              OR EXISTS (
                  SELECT 1 FROM master_services ms2
                  WHERE ms2.master_id = mp.id
                    AND ms2.is_active = true
                    AND ms2.category = CAST(:category AS TEXT)
              )
          )
          -- Tiered mode: q and category OR-combine (name match wins tier 1,
          -- category match fills tiers 2-3) instead of the strict AND above.
          AND (
              :tiered = false
              OR mp.display_name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '!'
              OR EXISTS (
                  SELECT 1 FROM master_services mst
                  WHERE mst.master_id = mp.id
                    AND mst.is_active = true
                    AND (
                        mst.name ILIKE '%' || CAST(:query AS TEXT) || '%' ESCAPE '!'
                        OR mst.category = CAST(:category AS TEXT)
                    )
              )
          )
          AND (
              :priceMinKopecks IS NULL AND :priceMaxKopecks IS NULL
              OR EXISTS (
                  SELECT 1 FROM master_services ms_price
                  WHERE ms_price.master_id = mp.id AND ms_price.is_active = true
                    AND (:priceMinKopecks IS NULL OR ms_price.price_kopecks >= :priceMinKopecks)
                    AND (:priceMaxKopecks IS NULL OR ms_price.price_kopecks <= :priceMaxKopecks)
              )
          )
          AND (CAST(:lat AS DOUBLE PRECISION) IS NULL OR (
              mp.location IS NOT NULL
              AND ST_DWithin(
                mp.location,
                ST_SetSRID(ST_MakePoint(CAST(:lng AS DOUBLE PRECISION), CAST(:lat AS DOUBLE PRECISION)), 4326)::geography,
                CAST(:radiusMeters AS INTEGER)
              )
          ))
          AND (CAST(:bboxMinLat AS DOUBLE PRECISION) IS NULL OR (
              mp.location IS NOT NULL
              AND ST_Intersects(
                CAST(mp.location AS geometry),
                ST_MakeEnvelope(
                  CAST(:bboxMinLng AS DOUBLE PRECISION),
                  CAST(:bboxMinLat AS DOUBLE PRECISION),
                  CAST(:bboxMaxLng AS DOUBLE PRECISION),
                  CAST(:bboxMaxLat AS DOUBLE PRECISION),
                  4326
                )
              )
          ))
          -- Moscow-market metro filter. OPTIONAL: when :metro is NULL the branch
          -- short-circuits (hot path unchanged). A master whose point falls within
          -- the named METRO landmark radius passes. NULL lat/lng is excluded by the
          -- explicit guard (ST_MakePoint of NULL would also just yield no match).
          AND (:metro IS NULL OR (
              mp.latitude IS NOT NULL AND mp.longitude IS NOT NULL
              AND EXISTS (
                  SELECT 1 FROM public.landmarks lm_metro
                  WHERE lm_metro.type = 'METRO'
                    AND lower(lm_metro.name) = lower(CAST(:metro AS TEXT))
                    AND ST_DWithin(
                        lm_metro.location,
                        ST_SetSRID(ST_MakePoint(mp.longitude, mp.latitude), 4326)::geography,
                        lm_metro.radius_meters
                    )
              )
          ))
          -- Moscow-market district filter (same shape, DISTRICT landmark type).
          AND (:district IS NULL OR (
              mp.latitude IS NOT NULL AND mp.longitude IS NOT NULL
              AND EXISTS (
                  SELECT 1 FROM public.landmarks lm_dist
                  WHERE lm_dist.type = 'DISTRICT'
                    AND lower(lm_dist.name) = lower(CAST(:district AS TEXT))
                    AND ST_DWithin(
                        lm_dist.location,
                        ST_SetSRID(ST_MakePoint(mp.longitude, mp.latitude), 4326)::geography,
                        lm_dist.radius_meters
                    )
              )
          ))
          AND (:minRating IS NULL OR COALESCE(mp.avg_rating, 0) >= CAST(:minRating AS DOUBLE PRECISION))
          AND (:availableToday = false OR (
              (mp.vacation_start IS NULL OR mp.vacation_end IS NULL
               OR CAST(:today AS DATE) < mp.vacation_start OR CAST(:today AS DATE) > mp.vacation_end)
              AND NOT EXISTS (
                  SELECT 1 FROM master_schedule_exceptions mse
                  WHERE mse.master_id = mp.id AND mse.exception_date = CAST(:today AS DATE) AND mse.type = 'DAY_OFF'
              )
              AND (
                  EXISTS (SELECT 1 FROM master_schedules ms_sched
                          WHERE ms_sched.master_id = mp.id AND ms_sched.day_of_week = CAST(:todayDow AS TEXT))
                  OR EXISTS (SELECT 1 FROM master_schedule_exceptions mse2
                             WHERE mse2.master_id = mp.id AND mse2.exception_date = CAST(:today AS DATE) AND mse2.type = 'CUSTOM_HOURS')
                  -- «Цикличный график» (Feature 4): a CYCLIC master has NO master_schedules rows,
                  -- so the weekly branch above always misses them. Reason over the rotation instead,
                  -- byte-for-byte parity with SlotEngine.CyclicSchedule.isWorkingDay + isWithinValidity:
                  -- today must be on/after the anchor (day 0 = first work day), fall on a work day of
                  -- the (work+off) cycle, and sit inside the optional validity window. Since :today >=
                  -- anchor the day-diff is non-negative, so `%` matches the Kotlin plain modulo (no
                  -- floorMod needed). Vacation/DAY_OFF above still take precedence, as the resolver does.
                  OR (
                      mp.schedule_type = 'CYCLIC'
                      AND mp.cycle_work_days IS NOT NULL AND mp.cycle_off_days IS NOT NULL
                      AND mp.cycle_anchor_date IS NOT NULL
                      AND (mp.cycle_work_days + mp.cycle_off_days) > 0
                      AND CAST(:today AS DATE) >= mp.cycle_anchor_date
                      AND ((CAST(:today AS DATE) - mp.cycle_anchor_date) % (mp.cycle_work_days + mp.cycle_off_days)) < mp.cycle_work_days
                      AND (mp.schedule_effective_from IS NULL OR CAST(:today AS DATE) >= mp.schedule_effective_from)
                      AND (mp.schedule_effective_to IS NULL OR CAST(:today AS DATE) <= mp.schedule_effective_to)
                  )
              )
          ))
        ORDER BY
            "matchTier" ASC,
            CASE WHEN :sort = 'DISTANCE' AND CAST(:lat AS DOUBLE PRECISION) IS NOT NULL AND mp.location IS NOT NULL THEN
              ST_Distance(mp.location, ST_SetSRID(ST_MakePoint(CAST(:lng AS DOUBLE PRECISION), CAST(:lat AS DOUBLE PRECISION)), 4326)::geography)
            ELSE 2147483647 END ASC,
            CASE WHEN :sort = 'RATING' THEN COALESCE(mp.avg_rating, 0) ELSE 0 END DESC,
            CASE WHEN :sort = 'POPULAR' THEN COALESCE(b.booking_count, 0) * 3 + mp.favorites_count ELSE 0 END DESC,
            CASE WHEN :sort = 'NEWEST' THEN EXTRACT(EPOCH FROM mp.created_at) ELSE 0 END DESC,
            CASE WHEN mp.is_featured THEN 0 ELSE 1 END,
            COALESCE(mp.avg_rating, 0) DESC,
            mp.id
        LIMIT :limit OFFSET :offset
        """,
        nativeQuery = true,
    )
    fun searchMasters(
        @Param("query") query: String?,
        @Param("city") city: String?,
        @Param("salonId") salonId: UUID?,
        @Param("sort") sort: String,
        @Param("category") category: String? = null,
        @Param("priceMinKopecks") priceMinKopecks: Long? = null,
        @Param("priceMaxKopecks") priceMaxKopecks: Long? = null,
        @Param("minRating") minRating: Double? = null,
        @Param("availableToday") availableToday: Boolean = false,
        @Param("today") today: LocalDate? = null,
        @Param("todayDow") todayDow: String? = null,
        @Param("lat") lat: Double? = null,
        @Param("lng") lng: Double? = null,
        @Param("radiusMeters") radiusMeters: Int? = null,
        @Param("bboxMinLat") bboxMinLat: Double? = null,
        @Param("bboxMinLng") bboxMinLng: Double? = null,
        @Param("bboxMaxLat") bboxMaxLat: Double? = null,
        @Param("bboxMaxLng") bboxMaxLng: Double? = null,
        @Param("limit") limit: Int = 200,
        // M5 — always 0 in practice: MasterCatalogService fetches one limit-bounded candidate
        // set and pages IN-MEMORY. Do NOT pass a non-zero offset — deep OFFSET over the dynamic
        // multi-key ORDER BY below forces a full sort-and-discard. Use a keyset cursor instead.
        @Param("offset") offset: Int = 0,
        // Catalog tax-visibility policy. NO default — every caller MUST pass the
        // computed flag explicitly, so a forgotten arg can't silently leak NOT_SET
        // masters when payments are ON.
        @Param("requireTax") requireTax: Boolean,
        // Optional specialization tag key (single-select catalog filter).
        @Param("specialization") specialization: String? = null,
        // Avito-style tiered mode — ONLY meaningful when BOTH query and
        // category are non-null (MasterCatalogService derives it). Switches
        // q+category from strict AND to OR-with-ranking and relaxes the city
        // filter into a ranking dimension (see the matchTier SELECT column).
        @Param("tiered") tiered: Boolean = false,
        // Optional Moscow-market landmark filters. NULL = not applied (hot path).
        @Param("metro") metro: String? = null,
        @Param("district") district: String? = null,
    ): List<MasterSearchProjection>

    fun findAllByDeletionRequestedAtBeforeAndDeletionFinalizedAtIsNull(cutoff: java.time.Instant): List<MasterProfile>

    /**
     * Backing counts for the `masters_public_catalog_count` gauge (MasterCatalogService).
     * V23 — moderation-aware so the gauge tracks actually-visible (APPROVED) masters.
     */
    fun countByIsActiveTrueAndModerationStatus(
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
    ): Long
    fun countByIsActiveTrueAndTaxStatusNotAndModerationStatus(
        taxStatus: com.qleex.masters.enums.TaxStatus,
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
    ): Long

    // Account-status-aware gauge counts (Phase 5): a banned/suspended/pending-deletion/
    // deleted owner is NOT counted, matching MasterVisibilityPolicy + searchMasters, so
    // the public-catalog gauge tracks actually-visible masters. `User_Status` navigates
    // the user association explicitly.
    fun countByIsActiveTrueAndModerationStatusAndUser_Status(
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
        userStatus: com.qleex.users.enums.UserStatus,
    ): Long
    fun countByIsActiveTrueAndTaxStatusNotAndModerationStatusAndUser_Status(
        taxStatus: com.qleex.masters.enums.TaxStatus,
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
        userStatus: com.qleex.users.enums.UserStatus,
    ): Long

    // ── V23 master-profile moderation ────────────────────────────────────────

    /**
     * Row-lock a profile for a moderation transition (approve/reject/block) so two
     * admins racing on the same profile serialise — single winner under the lock.
     * Mirrors BookingRepository.findByIdForUpdate.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM MasterProfile m WHERE m.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): java.util.Optional<MasterProfile>

    /** Admin moderation queue, filtered by status. Backed by idx_master_profiles_pending for PENDING. */
    fun findAllByModerationStatus(
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
        pageable: Pageable,
    ): Page<MasterProfile>

    /**
     * Admin city-requests queue: masters who registered with an off-platform city
     * ("моего города нет в списке") → cityId IS NULL. Newest-first so fresh demand
     * surfaces on top. Backed by idx_master_profiles_city_pending (V68).
     */
    fun findAllByCityIdIsNullAndIsActiveTrueOrderByCreatedAtDesc(pageable: Pageable): Page<MasterProfile>

    /** Observability: count of profiles currently in a given moderation status (gauge). */
    fun countByModerationStatus(
        moderationStatus: com.qleex.masters.enums.MasterModerationStatus,
    ): Long

    /** Admin "needs attention": count of profiles in a given address-verification status. */
    fun countByAddressVerification(
        addressVerification: com.qleex.masters.enums.AddressVerificationStatus,
    ): Long

    /** Observability: the oldest pending submission instant (drives queue-age SLA gauge). */
    @Query(
        "SELECT MIN(m.submittedAt) FROM MasterProfile m WHERE m.moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PENDING",
    )
    fun findOldestPendingSubmittedAt(): Instant?
}
