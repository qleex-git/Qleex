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
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
class PushEndpointService(
    private val repository: PushEndpointRepository,
    private val properties: WebPushProperties,
) {
    private val log = LoggerFactory.getLogger(PushEndpointService::class.java)

    @Transactional
    fun subscribe(user: User, dto: RegisterPushEndpointDto, userAgent: String?): PushEndpointInfoDto {
        require(dto.endpoint.startsWith("https://")) { "Push endpoint must be HTTPS" }
        require(dto.keys != null) { "Web Push keys (p256dh, auth) are required" }

        val existing = repository.findByUserIdAndPlatformAndEndpoint(user.id!!, PushPlatform.WEB, dto.endpoint)
        if (existing != null) {
            existing.p256dh = dto.keys.p256dh
            existing.authSecret = dto.keys.auth
            existing.userAgent = userAgent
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
            platform = PushPlatform.WEB,
            provider = PushProvider.WEB_PUSH,
            endpoint = dto.endpoint,
            p256dh = dto.keys.p256dh,
            authSecret = dto.keys.auth,
            userAgent = userAgent,
            deviceLabel = dto.deviceLabel,
            lastSeenAt = Instant.now(),
        )
        val saved = repository.save(endpoint)
        log.info("push.endpoint.registered: userId={}, platform=WEB", user.id)
        return toDto(saved, dto.endpoint)
    }

    @Transactional
    fun unsubscribe(user: User, endpointUrl: String) {
        val existing = repository.findByUserIdAndPlatformAndEndpoint(user.id!!, PushPlatform.WEB, endpointUrl)
        if (existing != null && existing.status != EndpointStatus.REVOKED) {
            existing.status = EndpointStatus.REVOKED
            repository.save(existing)
            log.info("push.endpoint.revoked: userId={}, platform=WEB", user.id)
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

    @Scheduled(cron = "0 0 3 * * *")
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
