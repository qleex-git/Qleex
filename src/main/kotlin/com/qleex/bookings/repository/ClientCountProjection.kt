package com.qleex.bookings.repository

import java.util.UUID

interface ClientCountProjection {
    fun getClientId(): UUID
    fun getCount(): Long
}
