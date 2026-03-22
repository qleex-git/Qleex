package com.qleex.retention.dto

import java.time.Instant
import java.util.UUID

interface RebookCandidateProjection {
    fun getClientId(): UUID
    fun getClientName(): String?
    fun getClientChatId(): Long?
    fun getMasterId(): UUID
    fun getMasterProfileId(): UUID
    fun getMasterDisplayName(): String
    fun getMasterSlug(): String?
    fun getMasterTimezone(): String
    fun getLastServiceId(): UUID
    fun getLastServiceName(): String
    fun getLastServiceActive(): Boolean
    fun getLastVisitAt(): Instant
}
