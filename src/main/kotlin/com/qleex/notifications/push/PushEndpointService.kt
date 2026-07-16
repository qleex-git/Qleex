package com.qleex.notifications.push

import com.qleex.notifications.push.dto.PushEndpointInfoDto
import com.qleex.notifications.push.dto.RegisterPushEndpointDto
import com.qleex.notifications.push.entity.PushEndpoint
import com.qleex.notifications.push.enums.EndpointStatus
import com.qleex.notifications.push.enums.PushPlatform
import com.qleex.notifications.push.enums.PushProvider
import com.qleex.notifications.push.repository.PushEndpointRepository
import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

/** Cap the stored User-Agent: web sends a long browser UA, native a short app UA — bound what we persist. */
private const val USER_AGENT_MAX_LEN = 512

/** APNs device tokens are hexadecimal; they flow into the APNs request URL path, so reject non-hex. */
private val APNS_TOKEN_PATTERN = Regex("[0-9a-fA-F]+")

@Service
class PushEndpointService(
    private val repository: PushEndpointRepository,
    private val properties: WebPushProperties,
) {
    private val log = LoggerFactory.getLogger(PushEndpointService::class.java)

    @Transactional
    fun subscribe(user: User, dto: RegisterPushEndpointDto, userAgent: String?): PushEndpointInfoDto {
        val platform = dto.platform ?: PushPlatform.WEB
        val provider = resolveProvider(platform, dto.provider)
        validateRegistration(platform, provider, dto)

        val truncatedUserAgent = userAgent?.take(USER_AGENT_MAX_LEN)

        val existing = repository.findByUserIdAndPlatformAndEndpoint(user.id!!, platform, dto.endpoint)
        if (existing != null) {
            // provider can legitimately change on re-registration (e.g. a device that drops GMS and
            // re-registers the same token slot via RuStore) — keep it current so delivery routes right.
            existing.provider = provider
            existing.p256dh = dto.keys?.p256dh
            existing.authSecret = dto.keys?.auth
            existing.userAgent = truncatedUserAgent
            existing.deviceLabel = dto.deviceLabel ?: existing.deviceLabel
            existing.lastSeenAt = Instant.now()
            existing.status = EndpointStatus.ACTIVE
            existing.failureCount = 0
            val saved = repository.save(existing)
            return toDto(saved, dto.endpoint)
        }

        evictIfNeeded(user.id!!)

        val endpoint = PushEndpoint(
            user = user,
            platform = platform,
            provider = provider,
            endpoint = dto.endpoint,
            p256dh = dto.keys?.p256dh,
            authSecret = dto.keys?.auth,
            userAgent = truncatedUserAgent,
            deviceLabel = dto.deviceLabel,
            lastSeenAt = Instant.now(),
        )
        val saved = repository.save(endpoint)
        log.info("push.endpoint.registered: userId={}, platform={}, provider={}", user.id, platform, provider)
        return toDto(saved, dto.endpoint)
    }

    @Transactional
    fun unsubscribe(user: User, endpointUrl: String, platform: PushPlatform = PushPlatform.WEB) {
        val existing = repository.findByUserIdAndPlatformAndEndpoint(user.id!!, platform, endpointUrl)
        if (existing != null && existing.status != EndpointStatus.REVOKED) {
            existing.status = EndpointStatus.REVOKED
            repository.save(existing)
            log.info("push.endpoint.revoked: userId={}, platform={}", user.id, platform)
        }
    }

    /** WEB and IOS have a single implied transport; ANDROID must name one of FCM/RUSTORE/HMS. */
    private fun resolveProvider(platform: PushPlatform, provider: PushProvider?): PushProvider =
        when (platform) {
            PushPlatform.WEB -> provider ?: PushProvider.WEB_PUSH
            PushPlatform.IOS -> provider ?: PushProvider.APNS
            PushPlatform.ANDROID -> requireNotNull(provider) {
                "provider is required for ANDROID push endpoints (FCM, RUSTORE, or HMS)"
            }
        }

    private fun validateRegistration(platform: PushPlatform, provider: PushProvider, dto: RegisterPushEndpointDto) {
        val providerFitsPlatform = when (platform) {
            PushPlatform.WEB -> provider == PushProvider.WEB_PUSH
            PushPlatform.IOS -> provider == PushProvider.APNS
            PushPlatform.ANDROID ->
                provider == PushProvider.FCM || provider == PushProvider.RUSTORE || provider == PushProvider.HMS
        }
        require(providerFitsPlatform) { "Provider $provider is not valid for platform $platform" }

        if (platform == PushPlatform.WEB) {
            require(dto.endpoint.startsWith("https://")) { "Web Push endpoint must be HTTPS" }
            require(dto.keys != null) { "Web Push keys (p256dh, auth) are required" }
        } else {
            // Native: dto.endpoint is an opaque device token; Web Push keys must not be present.
            require(dto.keys == null) { "Native push endpoints must not include Web Push keys" }
            // APNs tokens are hex and are interpolated into the APNs request URL path — reject
            // anything else to close a path-injection surface. (FCM/RuStore/HMS tokens travel in a
            // JSON body and are escaped by the serializer, so no equivalent gate is needed there.)
            if (provider == PushProvider.APNS) {
                require(dto.endpoint.matches(APNS_TOKEN_PATTERN)) { "APNs device token must be hexadecimal" }
            }
        }
    }

    fun getActiveEndpoints(userId: UUID): List<PushEndpoint> =
        repository.findAllByUserIdAndStatus(userId, EndpointStatus.ACTIVE)

    fun listForUser(userId: UUID, currentEndpoint: String? = null): List<PushEndpointInfoDto> =
        repository.findAllByUserId(userId).map { toDto(it, currentEndpoint) }

    fun hasActiveEndpoints(userId: UUID): Boolean =
        repository.existsByUserIdAndStatus(userId, EndpointStatus.ACTIVE)

    @Transactional
    fun markSuccess(endpointId: UUID) {
        repository.findById(endpointId).ifPresent {
            it.lastSuccessAt = Instant.now()
            it.failureCount = 0
            repository.save(it)
        }
    }

    /**
     * Record a transient delivery failure (provider 5xx / rate-limit / expired-auth-token) that is
     * NOT attributable to the device token. Updates [PushEndpoint.lastFailureAt] for observability
     * but does NOT increment [PushEndpoint.failureCount] — a provider outage or a stale server-side
     * auth token must not accumulate toward the prune threshold and expire otherwise-valid endpoints.
     */
    @Transactional
    fun markTransientFailure(endpointId: UUID) {
        repository.findById(endpointId).ifPresent {
            it.lastFailureAt = Instant.now()
            repository.save(it)
        }
    }

    @Transactional
    fun markFailure(endpointId: UUID, permanent: Boolean) {
        repository.findById(endpointId).ifPresent {
            it.lastFailureAt = Instant.now()
            it.failureCount++
            if (permanent || it.failureCount >= properties.maxFailureCount) {
                it.status = EndpointStatus.EXPIRED
                log.info("push.endpoint.expired: id={}, failureCount={}, permanent={}", endpointId, it.failureCount, permanent)
            }
            repository.save(it)
        }
    }

    @Transactional
    fun pruneStaleEndpoints() {
        val cutoff = Instant.now().minus(properties.staleDays.toLong(), ChronoUnit.DAYS)
        val stale = repository.findStaleEndpoints(cutoff, properties.maxFailureCount)
        if (stale.isEmpty()) return

        for (ep in stale) {
            ep.status = EndpointStatus.EXPIRED
        }
        repository.saveAll(stale)
        log.info("push.endpoint.pruned: count={}", stale.size)
    }

    private fun evictIfNeeded(userId: UUID) {
        val count = repository.countByUserId(userId)
        if (count < properties.maxEndpointsPerUser) return

        val all = repository.findAllByUserId(userId).sortedWith(
            compareBy<PushEndpoint> { if (it.status == EndpointStatus.ACTIVE) 1 else 0 }
                .thenBy { it.lastSeenAt ?: Instant.EPOCH }
        )
        val toEvict = all.take(count - properties.maxEndpointsPerUser + 1)
        for (ep in toEvict) {
            ep.status = EndpointStatus.EXPIRED
        }
        repository.saveAll(toEvict)
        log.info("push.endpoint.evicted: userId={}, count={}", userId, toEvict.size)
    }

    private fun toDto(ep: PushEndpoint, currentEndpoint: String? = null) = PushEndpointInfoDto(
        id = ep.id!!,
        platform = ep.platform.name,
        deviceLabel = ep.deviceLabel,
        userAgent = ep.userAgent,
        status = ep.status.name,
        createdAt = ep.createdAt,
        isCurrentBrowser = currentEndpoint != null && ep.endpoint == currentEndpoint,
    )
}
