package com.qleex.notifications.enums

enum class NotificationEntityType {
    BOOKING, TICKET, REVIEW, PAYMENT, MASTER, WAITLIST,

    /** A bookingless pair-chat thread — the inbox/deep-link target is the thread, not a booking. */
    CHAT_THREAD,
}
