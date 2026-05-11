package com.qleex.fns.dto

import com.qleex.fns.FnsBindStatus
import java.time.Instant

/**
 * Response of `POST /api/v1/app/masters/me/fns/bind/intent`.
 *
 * Carries everything the master needs to complete the «Мой налог»
 * partnership grant on their phone, plus a flag (`ready`) telling the
 * frontend whether the platform's KPE certificate is configured (false
 * = stub mode, the bind will not actually transit to ФНС).
 */
data class FnsBindIntentResponse(
    val status: FnsBindStatus,
    val partnerName: String,
    val partnerInn: String,
    val instructions: List<String>,
    val requestedPermissions: List<String>,
    val expiresAt: Instant,
    val ready: Boolean,
)
