package com.qleex.notifications.push.payload

data class PushPayload(
    val title: String,
    val body: String,
    val icon: String? = null,
    val badge: String? = null,
    val imageUrl: String? = null,
    val collapseKey: String,
    val priority: PushPriority = PushPriority.NORMAL,
    val ttlSeconds: Int = 86400,
    val navigation: PushNavigation,
)

data class PushNavigation(
    val entityType: String,
    val entityId: String?,
    val webUrl: String,
)

enum class PushPriority { NORMAL, HIGH }
