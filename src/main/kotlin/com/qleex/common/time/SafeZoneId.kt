package com.qleex.common.time

import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Returns the [ZoneId] parsed from [timezone], or [ZoneOffset.UTC] if the value is
 * null, blank, or not a valid timezone identifier.
 *
 * Use in read paths that accept a stored timezone string. A malformed value must
 * never propagate as an unhandled [java.time.DateTimeException] and crash the request.
 * Write paths should still validate the timezone before persisting.
 */
fun safeZoneId(timezone: String?): ZoneId =
    if (timezone.isNullOrBlank()) ZoneOffset.UTC
    else runCatching { ZoneId.of(timezone) }.getOrDefault(ZoneOffset.UTC)
