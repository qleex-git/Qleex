package com.qleex.notifications.push.enums

/**
 * Push delivery transport (NOT the app store). One value per distinct wire
 * protocol / provider SDK:
 *  - WEB_PUSH — browser Web Push (VAPID).
 *  - APNS     — Apple Push Notification service (all iOS builds, any store).
 *  - FCM      — Firebase Cloud Messaging (Android with Google Play Services;
 *               best-effort in RF — Google/Firebase is geo-unreliable there).
 *  - RUSTORE  — RuStore Push (primary Android transport in RF; works without GMS).
 *  - HMS      — Huawei Push Kit (AppGallery builds / Huawei devices).
 *
 * Stores (App Store, Google Play, RuStore, AppGallery, Samsung Galaxy Store,
 * Xiaomi GetApps, …) are a distribution/CI concern, not a transport: Samsung and
 * Xiaomi devices deliver via FCM (or RUSTORE/HMS when GMS is absent), so they need
 * no dedicated provider here.
 */
enum class PushProvider { WEB_PUSH, APNS, FCM, RUSTORE, HMS }
