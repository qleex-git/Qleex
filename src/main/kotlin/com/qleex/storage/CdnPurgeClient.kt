package com.qleex.storage

import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Configuration
import org.springframework.stereotype.Component

/**
 * Provider-agnostic CDN cache invalidation. Today only Yandex CDN is
 * implemented; the abstraction lets a future migration to (e.g.)
 * Cloudflare or BunnyCDN swap impls without touching call sites.
 *
 * Implementations:
 *   - [YandexCdnPurgeClient] — when `app.cdn.yandex.enabled=true`.
 *   - [NoopCdnPurgeClient]   — fallback when no provider is enabled
 *     (dev / staging / pre-launch). Registered via @ConditionalOnMissingBean.
 *
 * Callers should wrap in `runCatching {}` — purge failure is non-fatal
 * (stale cache, not lost data).
 */
interface CdnPurgeClient {
    fun purge(paths: List<String>)
}

@Component
@ConditionalOnMissingBean(YandexCdnPurgeClient::class)
class NoopCdnPurgeClient : CdnPurgeClient {
    private val log = LoggerFactory.getLogger(NoopCdnPurgeClient::class.java)

    override fun purge(paths: List<String>) {
        // Edge cache is whatever it was. In dev there is no CDN; in
        // staging the bucket is direct-served. Nothing to do.
        if (paths.isNotEmpty()) {
            log.debug("CDN purge no-op (provider disabled): {} paths", paths.size)
        }
    }
}

/**
 * Holding place — the conditional bean wiring above doesn't need a
 * @Configuration class today, but importing this file is the safe
 * place to add additional CDN providers later (Cloudflare zones, etc).
 */
@Configuration
class CdnConfig
