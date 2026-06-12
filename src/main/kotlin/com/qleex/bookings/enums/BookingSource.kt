package com.qleex.bookings.enums

/**
 * Channel a booking originated from (attribution). DIRECT is the default when the client
 * starts from a master profile or the FE omits a source.
 */
enum class BookingSource {
    DIRECT,
    SEARCH,
    FAVORITE,
    REBOOK,
    GIFT_CARD,
    RECURRING,
}
