package com.qleex.users.dto

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.UUID

data class DataExportDto(
    // Schema bumped to 3 in 2026-05-26 (Stage 5) — added
    // `notificationSettings` (V71 / quiet-hours singleton) and
    // `notificationCategoryOptOuts` (existing `notification_category_opt_outs`
    // surface — previously absent from export despite carrying user
    // preferences, a 152-ФЗ ст.14 gap). Previous bump to 2 in 2026-05 —
    // added `sessions` (V68 / Stage 2), `pendingPhoneChanges` (V69 / Stage 3),
    // and `pendingEmailChanges` (Stage 3 review C2). A v2 consumer
    // deserialising a v3 payload encounters unknown sections; pre-bump
    // verification (Stage 5 step-0): no FE or BE consumer pins schemaVersion
    // (grep `=== 2` / `== 2` returned only the field declaration itself).
    val schemaVersion: Int = 3,
    val exportedAt: Instant,
    val platform: String = "Qleex",
    val scope: String = "All user data stored in Qleex application domain. Binary files exported as URLs. Capped sections declare truncation.",
    val user: UserExportSection,
    val authIdentities: List<AuthIdentityExportItem>,
    val bookings: ExportSection<BookingExportItem>,
    val reviews: List<ReviewExportItem>,
    val favorites: List<FavoriteExportItem>,
    val payments: List<PaymentExportItem>,
    val tickets: List<TicketExportItem>,
    val notifications: ExportSection<NotificationExportItem>,
    val notificationPreferences: List<NotificationPreferenceExportItem>,
    val auditLog: ExportSection<AuditEventExportItem>,
    val masterProfile: MasterProfileExportSection?,
    val masterServices: List<MasterServiceExportItem>?,
    val masterSchedule: List<MasterScheduleExportItem>?,
    val masterScheduleExceptions: List<MasterScheduleExceptionExportItem>?,
    val masterPortfolioPhotos: List<PortfolioPhotoExportItem>?,
    val masterBookings: ExportSection<BookingExportItem>?,
    val reviewsReceived: List<ReviewExportItem>?,
    val payouts: List<PayoutExportItem>?,
    /** V68 — active refresh-token sessions. PD: IP-prefix + UA per session. */
    val sessions: List<SessionExportItem>,
    /**
     * V69 — pending phone changes (Stage 3 snazzy-swinging-river.md). PD:
     * old_phone + new_phone in E.164 form. 152-ФЗ ст. 14 requires the subject
     * to be able to access this data. Includes terminal-state rows (finalized
     * / reverted / revoked) for forensic completeness — the reaper purges
     * after the row's natural lifecycle, but until then the user has the
     * right to see what's stored.
     */
    val pendingPhoneChanges: List<PendingPhoneChangeExportItem>,
    /**
     * V49 — pending email changes (Phase 0 of email-system plan, Stage 3
     * review C2 closure). Same shape + rationale as [pendingPhoneChanges]
     * — symmetry across both identity-management surfaces. Previously the
     * email-pending table was silently absent from export despite carrying
     * comparable PII (old_email + new_email) — caught in the Stage 3 final
     * security review.
     */
    val pendingEmailChanges: List<PendingEmailChangeExportItem>,
    /**
     * Stage 5 — user-level notification settings (V71). Currently just
     * quiet-hours; null when the user never set them (table row absent).
     * 152-ФЗ ст.14 — subject's right to access their preference data.
     */
    val notificationSettings: NotificationSettingsExportItem?,
    /**
     * Stage 5 — per-category notification opt-outs. Each row records
     * "user disabled X marketing/soft category". Empty list when none.
     * Previously absent from export despite carrying user preferences.
     */
    val notificationCategoryOptOuts: List<NotificationCategoryOptOutExportItem>,
)

data class NotificationSettingsExportItem(
    val quietHoursStart: LocalTime?,
    val quietHoursEnd: LocalTime?,
    val quietHoursTz: String?,
    val createdAt: Instant,
    val updatedAt: Instant,
)

data class NotificationCategoryOptOutExportItem(
    val category: String,
    val createdAt: Instant,
)

data class SessionExportItem(
    val sessionId: UUID,
    val deviceId: String?,
    val userAgent: String?,
    val ipPrefix: String?,
    val lastUsedAt: Instant?,
    val createdAt: Instant,
    val expiresAt: Instant,
)

data class PendingPhoneChangeExportItem(
    val id: UUID,
    val oldPhone: String,
    val newPhone: String,
    val createdAt: Instant,
    val oldPhoneAlertSentAt: Instant,
    val revertExpiresAt: Instant,
    val finalizedAt: Instant?,
    val revertedAt: Instant?,
    val revokedAt: Instant?,
    /** Derived: which terminal state, or "ACTIVE" if all three are null. */
    val status: String,
)

data class PendingEmailChangeExportItem(
    val id: UUID,
    val oldEmail: String,
    val newEmail: String,
    val createdAt: Instant,
    val oldEmailAlertSentAt: Instant,
    val revertExpiresAt: Instant,
    val finalizedAt: Instant?,
    val revertedAt: Instant?,
    val revokedAt: Instant?,
    /** Derived: which terminal state, or "ACTIVE" if all three are null. */
    val status: String,
)

data class ExportSection<T>(
    val total: Long,
    val exported: Int,
    val truncated: Boolean,
    val items: List<T>,
)

data class UserExportSection(
    val id: UUID,
    val role: String,
    val status: String,
    val name: String?,
    val accountContext: String,
    val createdAt: Instant,
    val deletionRequestedAt: Instant?,
    val deletionScheduledAt: Instant?,
)

data class AuthIdentityExportItem(
    val provider: String,
    val providerUserId: String,
    val verified: Boolean,
    val accountContext: String,
    val createdAt: Instant,
)

data class BookingExportItem(
    val id: UUID,
    val status: String,
    val masterName: String?,
    val serviceTitle: String?,
    val startsAt: Instant,
    val endsAt: Instant,
    val priceKopecks: Long,
    val paymentMode: String,
    val cancelledBy: String?,
    val cancelReason: String?,
    val isLateCancellation: Boolean,
    val rescheduleCount: Int,
    val discountAmountKopecks: Long,
    val createdAt: Instant,
)

data class ReviewExportItem(
    val id: UUID,
    val bookingId: UUID?,
    val rating: Int,
    val text: String?,
    val masterReply: String?,
    val masterReplyAt: Instant?,
    val createdAt: Instant,
)

data class FavoriteExportItem(
    val masterId: UUID,
    val masterDisplayName: String?,
    val createdAt: Instant,
)

data class PaymentExportItem(
    val id: UUID,
    val bookingId: UUID?,
    val amountKopecks: Long,
    val status: String,
    val role: String,
    val provider: String,
    val platformFeeKopecks: Long,
    val createdAt: Instant,
)

data class TicketExportItem(
    val id: UUID,
    val type: String,
    val category: String,
    val subject: String?,
    val status: String,
    val createdAt: Instant,
    val replies: List<TicketReplyExportItem>,
)

data class TicketReplyExportItem(
    val message: String,
    val isFromSupport: Boolean,
    val createdAt: Instant,
)

data class NotificationExportItem(
    val type: String,
    val title: String,
    val body: String,
    val entityType: String?,
    val entityId: UUID?,
    val read: Boolean,
    val createdAt: Instant,
)

data class NotificationPreferenceExportItem(
    val channel: String,
    val enabled: Boolean,
)

data class AuditEventExportItem(
    val action: String,
    val entityType: String?,
    val entityId: String?,
    val ipAddress: String?,
    val createdAt: Instant,
)

data class MasterProfileExportSection(
    val displayName: String,
    val bio: String?,
    val city: String,
    val timezone: String,
    val slug: String?,
    val avatarUrl: String?,
    val bufferMinutes: Int,
    val vacationStart: LocalDate?,
    val vacationEnd: LocalDate?,
    val platformFeePercent: String,
    val createdAt: Instant,
)

data class MasterServiceExportItem(
    val id: UUID,
    val name: String,
    val priceKopecks: Long,
    val durationMinutes: Int,
    val category: String?,
    val active: Boolean,
    val createdAt: Instant,
)

data class MasterScheduleExportItem(
    val dayOfWeek: String,
    val startTime: LocalTime,
    val endTime: LocalTime,
)

data class MasterScheduleExceptionExportItem(
    val date: LocalDate,
    val type: String,
    val customStartTime: LocalTime?,
    val customEndTime: LocalTime?,
)

data class PortfolioPhotoExportItem(
    val url: String,
    val position: Int,
)

data class PayoutExportItem(
    val id: UUID,
    val grossAmountKopecks: Long,
    val netAmountKopecks: Long,
    val platformFeeKopecks: Long,
    val status: String,
    val type: String,
    val createdAt: Instant,
    val processedAt: Instant?,
)
