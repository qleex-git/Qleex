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
    /**
     * Recipient's unread in-app notification count at send time, for the browser
     * Badging API (`navigator.setAppBadge`). Set by [PushDeliveryOrchestrator],
     * not the content builders. Null → the service worker shows a plain dot that
     * the app replaces with the exact total on next open.
     */
    val unread: Int? = null,
)

data class PushNavigation(
    val entityType: String,
    val entityId: String?,
    val webUrl: String,
)

enum class PushPriority { NORMAL, HIGH }
