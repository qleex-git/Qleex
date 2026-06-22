package com.qleex.users.entity

import com.qleex.auth.AccountContext
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Language
import com.qleex.users.enums.Role
import com.qleex.users.enums.UserStatus
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.time.Instant
import java.util.UUID

@Entity
@Table(name = "users")
class User(
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    val role: Role,

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var status: UserStatus = UserStatus.ACTIVE,

    var name: String? = null,

    @Column(name = "telegram_client_chat_id")
    var telegramClientChatId: Long? = null,

    @Column(name = "telegram_master_chat_id")
    var telegramMasterChatId: Long? = null,

    // Set when the user proves, via the Telegram "share phone" button, that their
    // Telegram account's verified phone matches (or, on first contact, becomes) the
    // account's main phone identity. V82.
    @Column(name = "telegram_phone_verified_at")
    var telegramPhoneVerifiedAt: Instant? = null,

    @Enumerated(EnumType.STRING)
    @Column(name = "account_context", nullable = false)
    var accountContext: AccountContext = AccountContext.CLIENT,

    @Column(name = "avatar_url")
    var avatarUrl: String? = null,

    @Column(name = "deletion_requested_at")
    var deletionRequestedAt: Instant? = null,

    @Column(name = "deletion_finalized_at")
    var deletionFinalizedAt: Instant? = null,

    @Column(name = "deletion_previous_status")
    var deletionPreviousStatus: String? = null,

    @Column(name = "deletion_last_restored_at")
    var deletionLastRestoredAt: Instant? = null,

    @Column(name = "last_data_export_at")
    var lastDataExportAt: Instant? = null,

    @Column(name = "last_earnings_export_at")
    var lastEarningsExportAt: Instant? = null,

    @Column(name = "password_hash")
    var passwordHash: String? = null,

    @Column(name = "failed_login_attempts")
    var failedLoginAttempts: Int = 0,

    @Column(name = "locked_until")
    var lockedUntil: Instant? = null,

    @Column(name = "password_changed_at")
    var passwordChangedAt: Instant? = null,

    /** Staff-only: optional expiry for a time-bound role grant (Phase 3b). Null = permanent.
     *  Never set on SUPER_ADMIN. When past, StaffAccessExpiryScheduler downgrades to CLIENT. */
    @Column(name = "role_expires_at")
    var roleExpiresAt: Instant? = null,

    /** Idempotency marker for the "access expiring soon" warning email. Cleared when expiry reset. */
    @Column(name = "role_expiry_warned_at")
    var roleExpiryWarnedAt: Instant? = null,

    /** Two-stage expiry-warning progress: 0=none, 1=7d window warned, 2=1d window warned (Phase 3b). */
    @Column(name = "role_expiry_warn_stage", nullable = false)
    var roleExpiryWarnStage: Int = 0,

    /** Last successful staff-login geo (SypexGeo/header city id) + when — for risk detection (Phase 4a). */
    @Column(name = "last_login_geoname_id")
    var lastLoginGeonameId: Long? = null,

    @Column(name = "last_login_at")
    var lastLoginAt: Instant? = null,

    /**
     * Staff-only: true when the account holds a TEMPORARY password (seeded root or
     * invited staff). While true, [com.qleex.security.MustChangePasswordInterceptor]
     * blocks every staff endpoint except self-service change-password + logout.
     * Cleared by the change-password flow. Defaults false (V75); non-staff never set it.
     */
    @Column(name = "must_change_password", nullable = false)
    var mustChangePassword: Boolean = false,

    /**
     * UX prompt flag (NOT a hard gate): set after a recovery-code login or removal of the last
     * passkey, so the frontend nudges the staff member to register a fresh passkey. The hard
     * mandatory-enroll gate is driven by app.auth.staff.mfa-required + a zero-credential check.
     * Defaults false (V76); non-staff never set it.
     */
    @Column(name = "must_reenroll_mfa", nullable = false)
    var mustReenrollMfa: Boolean = false,

    /**
     * User-facing locale for emails / push / SMS. Defaults to RU (primary market). Drives
     * `EmailTemplateRenderer` MessageSource lookups and Thymeleaf locale-aware date / currency
     * formatting. See `users.enums.Language`.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "preferred_language", nullable = false)
    var preferredLanguage: Language = Language.RU,

    /**
     * Self-declared gender. NOT_SPECIFIED is the privacy-respecting default. Editable from
     * `/settings/profile`. NOT a regulatory input — used only for service personalisation
     * (e.g. master-recommendation by gender preference).
     */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    var gender: com.qleex.users.enums.Gender = com.qleex.users.enums.Gender.NOT_SPECIFIED,

    /**
     * Optional self-declared date of birth. Validated ≥18 years at signup, ≥14 years on
     * profile edits. NOT a binding age proof — see [ageDeclaredAt] for that.
     */
    @Column(name = "birth_date")
    var birthDate: java.time.LocalDate? = null,

    /**
     * Timestamp of the binding 18+ self-declaration recorded at registration via the
     * AGE_DECLARATION legal-document acceptance flow. IMMUTABLE post-set (enforced by
     * application code in `UserController.patchProfile`).
     */
    @Column(name = "age_declared_at")
    var ageDeclaredAt: Instant? = null,

    /**
     * Per-account UI state — dismissals + preferences. Allowlist-bounded by
     * UiStateValidator; schema documented there. Mutated via atomic JSONB merge
     * in UserRepository.mergeUiState (native query) — never via JPA save() on this
     * field, otherwise read-modify-write loses concurrent updates.
     */
    @Column(name = "ui_state", columnDefinition = "jsonb", nullable = false)
    @JdbcTypeCode(SqlTypes.JSON)
    var uiState: Map<String, Any?> = emptyMap(),

    /**
     * Denormalized signup-channel attribution: the [AuthProvider] the user first
     * authenticated through. Captured ONCE at registration (the only write site is
     * [com.qleex.auth.registration.RegistrationService.findOrCreateUser]'s new-user
     * branch) and IMMUTABLE thereafter (`updatable = false`) — registration channel
     * never changes, mirroring [createdAt]. Nullable for rows created before V24
     * (backfilled from the earliest linked identity). Powers attribution analytics
     * without joining `user_auth_identities`.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "registration_provider", updatable = false)
    val registrationProvider: AuthProvider? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant = Instant.now(),

    /**
     * T1.1 — discriminates a fully-registered user from a master-created STUB (an off-platform
     * client logged by a master: no auth identity → can't sign in). Existing phone-stubs keep the
     * REGISTERED default (they DO have a PHONE identity). A STUB is promotable (phone-add → identity
     * → REGISTERED) or merged into an existing user; stubs are excluded from analytics/admin
     * counters and token issuance. See V43, [ContactKind].
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "contact_kind", nullable = false)
    var contactKind: ContactKind = ContactKind.REGISTERED,

    /** T1.1 — provenance: the master profile that created this STUB. Null for REGISTERED users.
     *  ON DELETE SET NULL — the stub (and its bookings) survives the master's deletion. */
    @Column(name = "created_by_master_id")
    var createdByMasterId: UUID? = null,

    /** T1.1 — recorded E.164 of a STUB that has a phone but no PHONE identity yet (e.g. from import).
     *  Drives promotion (phone-add) + dedup matching; promotion moves it into a real
     *  UserAuthIdentity(PHONE) and clears this. */
    @Column(name = "stub_phone_e164")
    var stubPhoneE164: String? = null,

    /** T1.1 — merge tombstone: when this stub was merged into another user, points at the survivor.
     *  Set rows are excluded from counters and cannot authenticate. See ClientMergeService. */
    @Column(name = "merged_into_user_id")
    var mergedIntoUserId: UUID? = null,

    /** T1.2 — the client-import batch that created this client (null unless created by an import).
     *  Lets revert-batch find exactly the rows a batch created. See ClientImportService. */
    @Column(name = "import_batch_id")
    var importBatchId: UUID? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
