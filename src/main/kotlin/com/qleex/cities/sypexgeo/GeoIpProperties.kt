package com.qleex.cities.sypexgeo

import jakarta.validation.constraints.Pattern
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.validation.annotation.Validated

/**
 * Top-level configuration for IP→city geolocation.
 *
 * The [provider] knob drives a 3-phase rollout from MaxMind nginx-edge to
 * SypexGeo backend lookups; see `docs/runbooks/sypexgeo-update.md` and the
 * approved plan at `~/.claude/plans/wise-yawning-sundae.md`.
 *
 * Phase 1 ships with default `provider=header` so the existing
 * `X-Geo-City-GeonameId` path is byte-for-byte unchanged. Operators flip to
 * `auto` after a validation window, then to `sypexgeo` once parity metrics
 * confirm the switch is safe.
 */
@Validated
@ConfigurationProperties(prefix = "app.geo")
data class GeoIpProperties(
    /**
     * Master switch for the `/api/v1/public/cities/detect` endpoint. When
     * `false` the controller is excluded via @ConditionalOnProperty and the
     * frontend middleware short-circuits its bootstrap. Existing operator
     * kill-switch — kept for backward compatibility.
     */
    val autoDetectEnabled: Boolean = true,
    /**
     * Geo provider:
     *  - `header`: read `X-Geo-City-GeonameId` set by nginx ngx_http_geoip2_module
     *    (current production path; default for Phase 1 dark-launch).
     *  - `auto`: try SypexGeo `.dat` first, fall back to header on miss.
     *  - `sypexgeo`: SypexGeo only (Phase 3 target — only flip after validation).
     */
    @field:Pattern(regexp = "header|sypexgeo|auto", message = "must be one of: header, sypexgeo, auto")
    val provider: String = "header",
    /**
     * HMAC pepper for Redis cache keys (`geo:v<dbBuildEpoch>:<hmac>`). When
     * blank, [com.qleex.cities.sypexgeo.HmacIpHasher] falls back to
     * `app.auth.otp.pepper` so we don't introduce a new secret to rotate.
     * Set explicitly only if you want geo-cache and OTP peppers rotated
     * independently.
     */
    val cachePepper: String = "",
)
