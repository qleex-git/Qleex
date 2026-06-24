package com.qleex.users.repository

import com.qleex.users.entity.User
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import jakarta.persistence.LockModeType
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

interface UserRepository : JpaRepository<User, UUID> {

    // clearAutomatically + flushAutomatically — Hibernate L1-cache fix. Без них
    // managed entity, загруженная вызывающим кодом перед updateRole(), остаётся
    // в session с прежним значением role; следующий findById() возвращает её же
    // → admin-API отвечает СТАРОЙ ролью клиенту. Audit-2026-05-09 finding B2.
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE User u SET u.role = :role WHERE u.id = :id")
    fun updateRole(@Param("id") id: UUID, @Param("role") role: Role): Int

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE User u SET u.status = :status WHERE u.id = :id")
    fun updateStatus(@Param("id") id: UUID, @Param("status") status: UserStatus): Int

    @Query("SELECT u FROM User u WHERE u.status = 'PENDING_DELETION' AND u.deletionRequestedAt < :cutoff")
    fun findExpiredPendingDeletion(@Param("cutoff") cutoff: Instant, pageable: Pageable): Page<User>

    fun countByRole(role: Role): Long

    // Last-active-SUPER_ADMIN guard: count only ACTIVE holders, so a role/status change
    // can't strand the platform with zero usable super-admins (e.g. when one is already BANNED).
    @Query("SELECT COUNT(u) FROM User u WHERE u.role = :role AND u.status = 'ACTIVE'")
    fun countActiveByRole(@Param("role") role: Role): Long

    // Replaces `findAll().filter { it.role in roles }` in digest schedulers
    // (ModerationDigestScheduler, TicketDigestScheduler). At table size this
    // loaded every user into JVM heap once per day. Targeted by role(s) at
    // SQL layer instead.
    fun findByRoleIn(roles: Collection<Role>): List<User>

    // Paged role filter for the admin account-management tabs (Пользователи / Мастера).
    fun findByRoleIn(roles: Collection<Role>, pageable: Pageable): Page<User>

    // T1.1 — stub isolation: master-created STUB contacts (off-platform CRM rows, not platform
    // accounts) are excluded from the admin user list (default + role tabs) and the "total users"
    // stat. They surface only via direct lookup / the master's own CRM.
    fun countByContactKindNot(contactKind: ContactKind): Long
    fun findByContactKindNot(contactKind: ContactKind, pageable: Pageable): Page<User>
    fun findByRoleInAndContactKindNot(roles: Collection<Role>, contactKind: ContactKind, pageable: Pageable): Page<User>

    // T1.1 — anti-abuse cap: a master's live (un-merged) name-only stubs. Uses the partial index
    // idx_users_stub_by_master. Caps unbounded `users` growth via the name-only walk-in path.
    fun countByCreatedByMasterIdAndContactKindAndMergedIntoUserIdIsNull(masterId: UUID, contactKind: ContactKind): Long

    // T1.2 — clients created by an import batch (for the revert report: survivors = post-import activity).
    fun countByImportBatchId(importBatchId: UUID): Long

    // T1.1 — stubs that recorded a phone but have no PHONE identity yet (e.g. imported): used for
    // the «Клиент …1234» last-4 fallback. Only returns rows that actually carry a stub phone.
    fun findByIdInAndStubPhoneE164IsNotNull(ids: Collection<UUID>): List<User>

    // T2.4 — claimable stubs for a registering phone: every live (un-merged) STUB that recorded this
    // E.164 across ALL masters (two masters can each have booked the same unregistered number). Rides
    // the partial index idx_users_stub_phone_e164. Drives the "Вы [имя]?" preview + the claim merge.
    fun findByStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(
        stubPhoneE164: String,
        contactKind: ContactKind,
    ): List<User>

    // T2.4 — walk-in stub reuse: this master's own live phone-STUB for a number, so a second walk-in
    // for the same unregistered client reuses the CRM row instead of creating a duplicate contact
    // (mirrors how the legacy find-or-create PHONE-identity path reused the same user). The explicit
    // contactKind = STUB filter keeps it from ever returning a REGISTERED row that happens to carry a
    // recorded stub_phone_e164.
    fun findFirstByCreatedByMasterIdAndStubPhoneE164AndContactKindAndMergedIntoUserIdIsNull(
        createdByMasterId: UUID,
        stubPhoneE164: String,
        contactKind: ContactKind,
    ): User?

    /**
     * Admin "needs attention" filter. Matches the per-row `needsAttention` flag in
     * AdminUserDto exactly: a master awaiting moderation, a master address needing
     * verification, OR any user with an unverified EMAIL/PHONE identity. Replaces the
     * dedicated portfolio/address queue tabs (admins discover work-items from the
     * users list). Rides the moderation_status / address_verification indexes on
     * master_profiles + the provider/verified columns on user_auth_identities.
     */
    @Query(
        "SELECT u FROM User u WHERE u.id IN (" +
            "SELECT m.user.id FROM MasterProfile m " +
            "WHERE m.moderationStatus = com.qleex.masters.enums.MasterModerationStatus.PENDING " +
            "OR m.addressVerification = com.qleex.masters.enums.AddressVerificationStatus.NEEDS_VERIFICATION" +
            ") OR u.id IN (" +
            "SELECT i.user.id FROM UserAuthIdentity i " +
            "WHERE i.verified = false AND i.provider IN (" +
            "com.qleex.users.enums.AuthProvider.EMAIL, com.qleex.users.enums.AuthProvider.PHONE))",
    )
    fun findNeedingAttention(pageable: Pageable): Page<User>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): User?

    // Phase 3b — time-bound roles. SUPER_ADMIN is excluded (never carries an expiry).
    @Query("SELECT u FROM User u WHERE u.roleExpiresAt IS NOT NULL AND u.roleExpiresAt < :now AND u.role <> com.qleex.users.enums.Role.SUPER_ADMIN")
    fun findExpiredStaffRoles(@Param("now") now: Instant): List<User>

    // All staff (non-SUPER_ADMIN) whose expiry falls within the warning window — the sweep decides per
    // row which stage (7d/1d) is due vs already sent (role_expiry_warn_stage).
    @Query(
        "SELECT u FROM User u WHERE u.roleExpiresAt IS NOT NULL AND u.roleExpiresAt BETWEEN :now AND :until " +
            "AND u.role <> com.qleex.users.enums.Role.SUPER_ADMIN",
    )
    fun findStaffWithUpcomingExpiry(@Param("now") now: Instant, @Param("until") until: Instant): List<User>

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE User u SET u.roleExpiryWarnStage = :stage, u.roleExpiryWarnedAt = :now WHERE u.id = :id")
    fun setRoleExpiryWarnStage(@Param("id") id: UUID, @Param("stage") stage: Int, @Param("now") now: Instant): Int

    // Atomic downgrade-on-expiry: role → CLIENT and clear the expiry markers in one statement
    // (avoids the detach/re-save hazard of updateRole's clearAutomatically with a loaded entity).
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE User u SET u.role = com.qleex.users.enums.Role.CLIENT, u.roleExpiresAt = null, u.roleExpiryWarnedAt = null WHERE u.id = :id")
    fun expireStaffRole(@Param("id") id: UUID): Int

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE User u SET u.roleExpiresAt = :expiresAt, u.roleExpiryWarnedAt = null, u.roleExpiryWarnStage = 0 WHERE u.id = :id")
    fun setRoleExpiry(@Param("id") id: UUID, @Param("expiresAt") expiresAt: Instant?): Int

    /**
     * Atomic shallow-merge of [patchJson] into [users.ui_state] via PostgreSQL
     * `jsonb || jsonb` operator. Two concurrent calls with disjoint keys both
     * land — the lost-update class of bug that Kotlin-side read-modify-write
     * (`user.uiState.toMutableMap().apply{putAll(...)}; save(user)`) creates is
     * precisely what `ui_state` exists to fix in user-facing UI dismissals;
     * we don't want to recreate it on the server.
     *
     * Native query bypasses JPA L1 cache — callers MUST refetch via findById
     * after invoking this if they need the merged row, OR re-read via a fresh
     * session.
     *
     * Returns the JDBC update-count (1 = row touched, 0 = no such user).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query(
        value = "UPDATE users SET ui_state = ui_state || CAST(:patch AS jsonb) WHERE id = :id",
        nativeQuery = true,
    )
    fun mergeUiState(@Param("id") id: UUID, @Param("patch") patchJson: String): Int
}
