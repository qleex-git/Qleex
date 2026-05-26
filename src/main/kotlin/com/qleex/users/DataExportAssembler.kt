package com.qleex.users

import com.qleex.users.dto.AuditEventExportItem
import com.qleex.users.dto.AuthIdentityExportItem
import com.qleex.users.dto.BookingExportItem
import com.qleex.users.dto.DataExportDto
import com.qleex.users.dto.ExportSection
import com.qleex.users.dto.PendingEmailChangeExportItem
import com.qleex.users.dto.PendingPhoneChangeExportItem
import com.qleex.users.dto.SessionExportItem
import com.qleex.users.dto.FavoriteExportItem
import com.qleex.users.dto.MasterProfileExportSection
import com.qleex.users.dto.MasterScheduleExceptionExportItem
import com.qleex.users.dto.MasterScheduleExportItem
import com.qleex.users.dto.MasterServiceExportItem
import com.qleex.users.dto.NotificationExportItem
import com.qleex.users.dto.NotificationPreferenceExportItem
import com.qleex.users.dto.PaymentExportItem
import com.qleex.users.dto.PayoutExportItem
import com.qleex.users.dto.PortfolioPhotoExportItem
import com.qleex.users.dto.ReviewExportItem
import com.qleex.users.dto.TicketExportItem
import com.qleex.users.dto.TicketReplyExportItem
import com.qleex.users.dto.UserExportSection
import com.qleex.users.entity.User
import com.qleex.users.enums.UserStatus
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
class DataExportAssembler {

    fun assemble(raw: RawExportData, user: User): DataExportDto {
        val now = Instant.now()

        return DataExportDto(
            exportedAt = now,
            user = UserExportSection(
                id = user.id!!,
                role = user.role.name,
                status = user.status.name,
                name = user.name,
                accountContext = user.accountContext.name,
                createdAt = user.createdAt,
                deletionRequestedAt = user.deletionRequestedAt,
                deletionScheduledAt = if (user.status == UserStatus.PENDING_DELETION)
                    user.deletionRequestedAt?.plus(30, ChronoUnit.DAYS) else null,
            ),
            authIdentities = raw.identities.map { identity ->
                AuthIdentityExportItem(
                    provider = identity.provider.name,
                    providerUserId = identity.providerUserId,
                    verified = identity.verified,
                    accountContext = identity.accountContext.name,
                    createdAt = identity.createdAt,
                )
            },
            bookings = ExportSection(
                total = raw.clientBookings.size.toLong(),
                exported = raw.clientBookings.size,
                truncated = false,
                items = raw.clientBookings.map { booking ->
                    BookingExportItem(
                        id = booking.id!!,
                        status = booking.status.name,
                        masterName = raw.bookingMasterNames[booking.id],
                        serviceTitle = raw.bookingServiceTitles[booking.id],
                        startsAt = booking.startsAt,
                        endsAt = booking.endsAt,
                        priceKopecks = booking.servicePriceSnapshotKopecks,
                        paymentMode = booking.paymentMode.name,
                        cancelledBy = booking.cancelledBy?.name,
                        cancelReason = booking.cancelReason,
                        isLateCancellation = booking.isLateCancellation,
                        rescheduleCount = booking.rescheduleCount,
                        discountAmountKopecks = booking.discountAmountKopecks,
                        createdAt = booking.createdAt,
                    )
                },
            ),
            reviews = raw.clientReviews.map { review ->
                ReviewExportItem(
                    id = review.id!!,
                    bookingId = review.booking.id,
                    rating = review.rating,
                    text = review.text,
                    masterReply = review.masterReply,
                    masterReplyAt = review.masterReplyAt,
                    createdAt = review.createdAt,
                )
            },
            favorites = raw.favorites.map { fav ->
                FavoriteExportItem(
                    masterId = fav.master.id!!,
                    masterDisplayName = raw.favoritesMasterNames[fav.master.id],
                    createdAt = fav.createdAt,
                )
            },
            payments = raw.payments.map { payment ->
                PaymentExportItem(
                    id = payment.id!!,
                    bookingId = payment.booking.id,
                    amountKopecks = payment.amountKopecks,
                    status = payment.status.name,
                    role = payment.role.name,
                    provider = payment.provider.name,
                    platformFeeKopecks = payment.platformFeeKopecks,
                    createdAt = payment.createdAt,
                )
            },
            tickets = raw.tickets.map { ticket ->
                val replies = raw.ticketReplies[ticket.id] ?: emptyList()
                TicketExportItem(
                    id = ticket.id!!,
                    type = ticket.type.name,
                    category = ticket.category.name,
                    subject = ticket.subject,
                    status = ticket.status.name,
                    createdAt = ticket.createdAt,
                    replies = replies.map { reply ->
                        TicketReplyExportItem(
                            message = reply.message,
                            isFromSupport = reply.author.id != ticket.author.id,
                            createdAt = reply.createdAt,
                        )
                    },
                )
            },
            notifications = ExportSection(
                total = raw.notifications.totalElements,
                exported = raw.notifications.numberOfElements,
                truncated = raw.notifications.totalElements > raw.notifications.numberOfElements,
                items = raw.notifications.content.map { notif ->
                    NotificationExportItem(
                        type = notif.type.name,
                        title = notif.title,
                        body = notif.body,
                        entityType = notif.entityType?.name,
                        entityId = notif.entityId,
                        read = notif.readAt != null,
                        createdAt = notif.createdAt,
                    )
                },
            ),
            notificationPreferences = raw.notificationPreferences.map { pref ->
                NotificationPreferenceExportItem(
                    channel = pref.channel.name,
                    enabled = pref.enabled,
                )
            },
            auditLog = ExportSection(
                total = raw.auditEvents.totalElements,
                exported = raw.auditEvents.numberOfElements,
                truncated = raw.auditEvents.totalElements > raw.auditEvents.numberOfElements,
                items = raw.auditEvents.content.map { event ->
                    AuditEventExportItem(
                        action = event.action,
                        entityType = event.entityType,
                        entityId = event.entityId,
                        ipAddress = event.ipAddress,
                        createdAt = event.createdAt,
                    )
                },
            ),
            masterProfile = raw.masterProfile?.let { mp ->
                MasterProfileExportSection(
                    displayName = mp.displayName,
                    bio = mp.bio,
                    city = mp.city,
                    timezone = mp.timezone,
                    slug = mp.slug,
                    avatarUrl = mp.avatarUrl,
                    bufferMinutes = mp.bufferMinutes,
                    vacationStart = mp.vacationStart,
                    vacationEnd = mp.vacationEnd,
                    platformFeePercent = mp.platformFeePercent.toPlainString(),
                    createdAt = mp.createdAt,
                )
            },
            masterServices = raw.masterServices?.map { svc ->
                MasterServiceExportItem(
                    id = svc.id!!,
                    name = svc.name,
                    priceKopecks = svc.priceKopecks,
                    durationMinutes = svc.durationMinutes,
                    category = svc.category?.name,
                    active = svc.isActive,
                    createdAt = svc.createdAt,
                )
            },
            masterSchedule = raw.masterSchedules?.map { sched ->
                MasterScheduleExportItem(
                    dayOfWeek = sched.dayOfWeek.name,
                    startTime = sched.startTime,
                    endTime = sched.endTime,
                )
            },
            masterScheduleExceptions = raw.masterScheduleExceptions?.map { exc ->
                MasterScheduleExceptionExportItem(
                    date = exc.exceptionDate,
                    type = exc.type.name,
                    customStartTime = exc.startTime,
                    customEndTime = exc.endTime,
                )
            },
            masterPortfolioPhotos = raw.masterPortfolioPhotos?.map { photo ->
                PortfolioPhotoExportItem(
                    url = photo.url,
                    position = photo.sortOrder,
                )
            },
            masterBookings = raw.masterBookings?.let { bookings ->
                ExportSection(
                    total = bookings.size.toLong(),
                    exported = bookings.size,
                    truncated = false,
                    items = bookings.map { booking ->
                        BookingExportItem(
                            id = booking.id!!,
                            status = booking.status.name,
                            masterName = null,
                            serviceTitle = booking.service.name,
                            startsAt = booking.startsAt,
                            endsAt = booking.endsAt,
                            priceKopecks = booking.servicePriceSnapshotKopecks,
                            paymentMode = booking.paymentMode.name,
                            cancelledBy = booking.cancelledBy?.name,
                            cancelReason = booking.cancelReason,
                            isLateCancellation = booking.isLateCancellation,
                            rescheduleCount = booking.rescheduleCount,
                            discountAmountKopecks = booking.discountAmountKopecks,
                            createdAt = booking.createdAt,
                        )
                    },
                )
            },
            reviewsReceived = raw.masterReviews?.map { review ->
                ReviewExportItem(
                    id = review.id!!,
                    bookingId = review.booking.id,
                    rating = review.rating,
                    text = review.text,
                    masterReply = review.masterReply,
                    masterReplyAt = review.masterReplyAt,
                    createdAt = review.createdAt,
                )
            },
            payouts = raw.masterPayouts?.map { payout ->
                PayoutExportItem(
                    id = payout.id!!,
                    grossAmountKopecks = payout.grossAmountKopecks,
                    netAmountKopecks = payout.netAmountKopecks,
                    platformFeeKopecks = payout.platformFeeKopecks,
                    status = payout.status.name,
                    type = payout.providerFlowType.name,
                    createdAt = payout.createdAt,
                    processedAt = payout.processedAt,
                )
            },
            sessions = raw.sessions.map { rt ->
                SessionExportItem(
                    sessionId = rt.sessionId,
                    deviceId = rt.deviceId,
                    userAgent = rt.userAgentShort,
                    ipPrefix = rt.ipPrefix,
                    lastUsedAt = rt.lastUsedAt,
                    createdAt = rt.createdAt,
                    expiresAt = rt.expiresAt,
                )
            },
            pendingPhoneChanges = raw.pendingPhoneChanges.map { row ->
                PendingPhoneChangeExportItem(
                    id = row.id,
                    oldPhone = row.oldPhone,
                    newPhone = row.newPhone,
                    createdAt = row.createdAt,
                    oldPhoneAlertSentAt = row.oldPhoneAlertSentAt,
                    revertExpiresAt = row.revertExpiresAt,
                    finalizedAt = row.finalizedAt,
                    revertedAt = row.revertedAt,
                    revokedAt = row.revokedAt,
                    status = when {
                        row.finalizedAt != null -> "FINALIZED"
                        row.revertedAt != null -> "REVERTED"
                        row.revokedAt != null -> "REVOKED"
                        else -> "ACTIVE"
                    },
                )
            },
            pendingEmailChanges = raw.pendingEmailChanges.map { row ->
                PendingEmailChangeExportItem(
                    id = row.id,
                    oldEmail = row.oldEmail,
                    newEmail = row.newEmail,
                    createdAt = row.createdAt,
                    oldEmailAlertSentAt = row.oldEmailAlertSentAt,
                    revertExpiresAt = row.revertExpiresAt,
                    finalizedAt = row.finalizedAt,
                    revertedAt = row.revertedAt,
                    revokedAt = row.revokedAt,
                    status = when {
                        row.finalizedAt != null -> "FINALIZED"
                        row.revertedAt != null -> "REVERTED"
                        row.revokedAt != null -> "REVOKED"
                        else -> "ACTIVE"
                    },
                )
            },
            notificationSettings = raw.notificationSettings?.let { s ->
                com.qleex.users.dto.NotificationSettingsExportItem(
                    quietHoursStart = s.quietHoursStart,
                    quietHoursEnd = s.quietHoursEnd,
                    quietHoursTz = s.quietHoursTz,
                    createdAt = s.createdAt,
                    updatedAt = s.updatedAt,
                )
            },
            notificationCategoryOptOuts = raw.notificationCategoryOptOuts.map { row ->
                com.qleex.users.dto.NotificationCategoryOptOutExportItem(
                    category = row.category.name,
                    createdAt = row.createdAt,
                )
            },
        )
    }
}
