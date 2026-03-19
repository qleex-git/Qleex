package com.qleex.bookings.recurring.dto

import com.qleex.bookings.recurring.enums.SeriesCancellationReason
import com.qleex.bookings.recurring.enums.SeriesCancelledBy
import java.util.UUID

data class RecurringSeriesEventData(
    val seriesId: UUID,
    val clientId: UUID,
    val masterId: UUID,
    val masterChatId: Long?,
    val clientChatId: Long?,
    val masterDisplayName: String,
    val serviceName: String,
    val intervalWeeks: Int,
    val dayOfWeek: String,
    val preferredTime: String,
    val cancellationReason: SeriesCancellationReason? = null,
    val cancelledBy: SeriesCancelledBy? = null,
)
