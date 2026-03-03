package com.qleex.analytics.dto

data class RealtimeDto(
    val activeUsersNow: Long,
    val bookingsCreatedToday: Long,
    val bookingsConfirmedToday: Long,
    val bookingsCompletedToday: Long,
    val pendingBookings: Long,
    val eventsLast5Min: Long,
    val topEventsLast5Min: List<EventCount>,
)

data class EventCount(
    val eventName: String,
    val count: Long,
)
