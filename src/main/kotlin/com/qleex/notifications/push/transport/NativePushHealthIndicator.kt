package com.qleex.notifications.push.transport

import com.qleex.notifications.push.WebPushProperties
import com.qleex.notifications.push.transport.apns.ApnsTokenProvider
import com.qleex.notifications.push.transport.fcm.FcmTokenProvider
import com.qleex.notifications.push.transport.hms.HmsTokenProvider
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.boot.health.contributor.Health
import org.springframework.boot.health.contributor.HealthIndicator
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Component

/**
 * Surfaces per-transport native-push credential health on `actuator/health/nativePush`.
 *
 * Push credentials (APNs .p8 / FCM SA key / RuStore token / HMS secret) are parsed lazily so a bad
 * one fails an individual push, not app startup — but that trades a boot crash for a *silent*
 * first-push failure. This indicator closes that gap: it eagerly validates every enabled transport's
 * credential and reports DOWN (so monitoring alerts within seconds of boot) WITHOUT taking the app
 * down, and logs the result once at startup for immediate visibility. This is the standard
 * "optional integration → health component, not a boot crash" pattern (cf. [SypexGeoHealthIndicator],
 * [EmailHealthIndicator]).
 *
 * Gated on `app.push.native.enabled` because if native registration is off there are no native
 * endpoints to deliver to, so the transport credentials are moot.
 */
@Component("nativePush")
@ConditionalOnProperty("app.push.native.enabled", havingValue = "true")
class NativePushHealthIndicator(
    private val properties: WebPushProperties,
    private val apns: ObjectProvider<ApnsTokenProvider>,
    private val fcm: ObjectProvider<FcmTokenProvider>,
    private val hms: ObjectProvider<HmsTokenProvider>,
) : HealthIndicator {
    private val log = LoggerFactory.getLogger(NativePushHealthIndicator::class.java)

    override fun health(): Health {
        val details = mutableMapOf<String, String>()
        var healthy = true
        val native = properties.native

        if (native.apns.enabled) healthy = check("apns", details) { apns.getObject().validate() } && healthy
        if (native.fcm.enabled) healthy = check("fcm", details) { fcm.getObject().validate() } && healthy
        if (native.hms.enabled) healthy = check("hms", details) { hms.getObject().validate() } && healthy
        if (native.rustore.enabled) {
            healthy = check("rustore", details) {
                require(native.rustore.serviceToken.isNotBlank()) { "service token is blank" }
                // projectId is interpolated into the send URL; a blank one 404s every send, which the
                // transport prunes as INVALID_RECIPIENT — so surface it here instead.
                require(native.rustore.projectId.isNotBlank()) { "projectId is blank" }
            } && healthy
        }

        val builder = if (healthy) Health.up() else Health.down()
        details.forEach { (name, value) -> builder.withDetail(name, value) }
        return builder.build()
    }

    private inline fun check(name: String, details: MutableMap<String, String>, validate: () -> Unit): Boolean =
        runCatching { validate() }.fold(
            onSuccess = { details[name] = "OK"; true },
            onFailure = { details[name] = "INVALID: ${it.message}"; false },
        )

    @EventListener(ApplicationReadyEvent::class)
    fun logAtStartup() {
        val health = health()
        if (health.status.code == "UP") {
            log.info("native push credentials validated: {}", health.details)
        } else {
            log.error("native push credentials INVALID — transport delivery will fail: {}", health.details)
        }
    }
}
