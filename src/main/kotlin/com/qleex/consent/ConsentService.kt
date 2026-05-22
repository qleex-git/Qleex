package com.qleex.consent

import com.qleex.consent.dto.ConsentPreferencesDto
import com.qleex.consent.dto.UpdateConsentDto
import com.qleex.consent.entity.ConsentAuditEntry
import com.qleex.consent.entity.ConsentPreferences
import com.qleex.consent.enums.AnalyticsConsentMode
import com.qleex.consent.enums.ConsentAuditAction
import com.qleex.consent.enums.ConsentCategory
import com.qleex.consent.enums.ConsentDecision
import com.qleex.consent.enums.ConsentPreset
import com.qleex.consent.repository.ConsentAuditLogRepository
import com.qleex.consent.repository.ConsentPreferencesRepository
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.cache.CacheManager
import org.springframework.cache.annotation.Cacheable
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class ConsentService(
    private val consentRepo: ConsentPreferencesRepository,
    private val auditRepo: ConsentAuditLogRepository,
    private val consentProperties: ConsentProperties,
    private val meterRegistry: MeterRegistry,
    private val cacheManager: CacheManager,
    // F89: route every wall-clock read through injected Clock so 152-ФЗ
    // consent records carry test-deterministic timestamps and there's a
    // single seam for time-travel scenarios (consent-version migration
    // re-prompts, audit window queries).
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    fun getPreferences(deviceId: String?, userId: UUID?): ConsentPreferencesDto {
        val entity = findConsent(deviceId, userId)
            ?: return ConsentPreferencesDto.undecided(consentProperties.policyVersion)
        return ConsentPreferencesDto.from(entity, consentProperties.policyVersion)
    }

    @Transactional
    fun updatePreferences(
        deviceId: String,
        userId: UUID?,
        dto: UpdateConsentDto,
        ip: String?,
        ua: String?,
    ): ConsentPreferencesDto {
        val entity = findOrCreate(deviceId, userId)
        val action = if (entity.consentVersion == 0) ConsentAuditAction.INITIAL else ConsentAuditAction.UPDATE

        applyPartialUpdate(entity, dto, action, ip, ua)

        entity.consentVersion = consentProperties.policyVersion
        entity.updatedAt = Instant.now(clock)
        consentRepo.save(entity)
        evictConsentCache(userId, deviceId)

        return ConsentPreferencesDto.from(entity, consentProperties.policyVersion)
    }

    @Transactional
    fun applyPreset(
        deviceId: String,
        userId: UUID?,
        preset: ConsentPreset,
        ip: String?,
        ua: String?,
    ): ConsentPreferencesDto {
        val normalized = ConsentNormalizer.fromPreset(preset)
        val dto = UpdateConsentDto(
            functional = normalized.functional,
            analytics = normalized.analytics,
            analyticsMode = normalized.analyticsMode,
            marketing = normalized.marketing,
        )
        return updatePreferences(deviceId, userId, dto, ip, ua)
    }

    // B7 — Route through `auditExecutor` (bounded + CALLER_RUNS) instead of
    // the unnamed default executor. With `spring.threads.virtual.enabled=true`,
    // the default executor is an unbounded virtual-thread pool: under a burst
    // of logins thousands of virtual threads would race for the HikariCP pool
    // (10 connections) holding consent-merge transactions. CALLER_RUNS pushes
    // back-pressure to the caller; bounded queue caps total concurrency.
    //
    // M7 — split the catch into a fine-grained pair so transient DB problems
    // page on-call (`consent.merge.error`) and expected race conditions (one
    // device merges twice in parallel) stay quiet (`consent.merge.race`). The
    // single `catch (e: Exception)` previously masked both as "warn" without
    // distinguishing — losing a real consent merge under DB outage would
    // breach 152-ФЗ obligation to honour the user's choice.
    @Async("auditExecutor")
    fun mergeOnLogin(deviceId: String, userId: UUID) {
        try {
            doMerge(deviceId, userId)
        } catch (e: DataIntegrityViolationException) {
            // Expected race: two parallel login flows for the same device. The
            // second loses the unique-key arbitration; the user's consent is
            // already merged correctly.
            log.debug("Consent merge race for user={} device={}", userId, deviceId)
            meterRegistry.counter("consent.merge.race").increment()
        } catch (e: Exception) {
            // Genuine failure — DB outage, deserialisation bug, unexpected
            // entity state. Page on-call so the consent record is not silently
            // lost (152-ФЗ requires honouring the user's stated choice).
            log.error("Consent merge failed for user={} device={}: {}", userId, deviceId, e.message, e)
            meterRegistry.counter("consent.merge.error").increment()
        }
    }

    @Cacheable(value = ["consent-mode"], key = "#userId != null ? 'u:' + #userId : 'd:' + (#deviceId ?: 'none')")
    fun getEffectiveAnalyticsMode(userId: UUID?, deviceId: String?): AnalyticsConsentMode {
        // Explicit precedence: userId → canonical user only, no device fallback
        if (userId != null) {
            val entity = consentRepo.findCanonicalByUserId(userId) ?: return AnalyticsConsentMode.OFF
            return if (entity.analytics == ConsentDecision.GRANTED) entity.analyticsMode else AnalyticsConsentMode.OFF
        }
        if (deviceId != null) {
            val entity = consentRepo.findAnonymousByDeviceId(deviceId) ?: return AnalyticsConsentMode.OFF
            return if (entity.analytics == ConsentDecision.GRANTED) entity.analyticsMode else AnalyticsConsentMode.OFF
        }
        return AnalyticsConsentMode.OFF
    }

    // --- Private ---

    private fun findConsent(deviceId: String?, userId: UUID?): ConsentPreferences? {
        if (userId != null) {
            consentRepo.findCanonicalByUserId(userId)?.let { return it }
        }
        if (deviceId != null) {
            consentRepo.findAnonymousByDeviceId(deviceId)?.let { return it }
        }
        return null
    }

    private fun findOrCreate(deviceId: String, userId: UUID?): ConsentPreferences {
        if (userId != null) {
            consentRepo.findCanonicalByUserId(userId)?.let { return it }
        }
        consentRepo.findAnonymousByDeviceId(deviceId)?.let { existing ->
            if (userId != null) {
                existing.userId = userId
                // Q4: bump updatedAt — attaching a userId to an anonymous
                // record is a state transition worth dating in the audit log.
                // Without this, `updatedAt` keeps the original anonymous-
                // creation timestamp and you can't tell when the user signed up.
                existing.updatedAt = Instant.now(clock)
                return consentRepo.save(existing)
            }
            return existing
        }
        // F89: pass clock-derived timestamps explicitly. The entity has
        // wall-clock defaults as a Hibernate fallback, but production paths
        // must use injected Clock so 152-ФЗ records carry deterministic
        // timestamps (test reproducibility + time-travel scenarios).
        val now = Instant.now(clock)
        return consentRepo.save(
            ConsentPreferences(
                deviceId = deviceId,
                userId = userId,
                createdAt = now,
                updatedAt = now,
            ),
        )
    }

    private fun applyPartialUpdate(
        entity: ConsentPreferences,
        dto: UpdateConsentDto,
        action: ConsentAuditAction,
        ip: String?,
        ua: String?,
    ) {
        dto.functional?.let { new ->
            if (new != entity.functional) {
                writeAudit(entity, action, ConsentCategory.FUNCTIONAL, entity.functional, new, ip, ua)
                entity.functional = new
            }
        }

        dto.analytics?.let { new ->
            if (new != entity.analytics) {
                writeAudit(entity, action, ConsentCategory.ANALYTICS, entity.analytics, new, ip, ua)
                entity.analytics = new
            }
        }

        // F88: analyticsMode mutation handled below after normalization so we
        // record only effective changes, not user-requested ones the
        // normalizer ends up coercing back to the existing value (e.g.
        // requesting BASIC while ANALYTICS is DENIED → forced to OFF).

        dto.marketing?.let { new ->
            if (new != entity.marketing) {
                writeAudit(entity, action, ConsentCategory.MARKETING, entity.marketing, new, ip, ua)
                entity.marketing = new
            }
        }

        // Normalize analytics mode
        val normalized = ConsentNormalizer.normalize(
            entity.functional, entity.analytics,
            dto.analyticsMode ?: entity.analyticsMode,
            entity.marketing,
        )
        val previousMode = entity.analyticsMode
        if (normalized.analyticsMode != previousMode) {
            // F88: emit a structured log + counter so analytics-mode changes
            // are observable for 152-FZ DPIA review. We do not write to
            // consent_audit_log because that table's `new_decision` column
            // is typed as ConsentDecision (granted/denied/undecided), not a
            // mode enum — adding a typed mode column requires a migration
            // and is tracked as a separate follow-up. Until then, the
            // grant/revoke of ANALYTICS itself is the legally controlling
            // event and is already audited above.
            log.info(
                "consent.analytics_mode.changed userId={} deviceId={} from={} to={} version={}",
                entity.userId, entity.deviceId, previousMode, normalized.analyticsMode,
                consentProperties.policyVersion,
            )
            meterRegistry.counter(
                "consent.analytics_mode.changed",
                "from", previousMode.name, "to", normalized.analyticsMode.name,
            ).increment()
        }
        entity.analyticsMode = normalized.analyticsMode
    }

    private fun writeAudit(
        entity: ConsentPreferences,
        action: ConsentAuditAction,
        category: ConsentCategory,
        oldDecision: ConsentDecision,
        newDecision: ConsentDecision,
        ip: String?,
        ua: String?,
    ) {
        auditRepo.save(
            ConsentAuditEntry(
                deviceId = entity.deviceId,
                userId = entity.userId,
                action = action,
                category = category,
                oldDecision = oldDecision,
                newDecision = newDecision,
                consentVersion = consentProperties.policyVersion,
                ipAddress = ip,
                userAgent = ua,
                createdAt = Instant.now(clock), // F89: clock-injected, not wall-clock default.
            ),
        )
    }

    @Transactional
    fun doMerge(deviceId: String, userId: UUID) {
        val userConsent = consentRepo.findCanonicalByUserId(userId)
        val deviceConsent = consentRepo.findAnonymousByDeviceId(deviceId)

        when {
            // Case A: User consent exists — canonical, no state change
            userConsent != null -> {
                meterRegistry.counter("consent.merge.user_wins").increment()
                if (deviceConsent != null) {
                    writeMergeAudit(deviceId, userId, ConsentAuditAction.MERGED_USER_WINS, userConsent)
                }
            }
            // Case B: No user consent, device exists — copy to user
            deviceConsent != null -> {
                meterRegistry.counter("consent.merge.from_device").increment()
                val now = Instant.now(clock) // F89: clock-injected.
                val userRow = ConsentPreferences(
                    deviceId = deviceId,
                    userId = userId,
                    functional = deviceConsent.functional,
                    analytics = deviceConsent.analytics,
                    analyticsMode = deviceConsent.analyticsMode,
                    marketing = deviceConsent.marketing,
                    consentVersion = deviceConsent.consentVersion,
                    createdAt = now,
                    updatedAt = now,
                )
                consentRepo.save(userRow)
                writeMergeAudit(deviceId, userId, ConsentAuditAction.MERGED_FROM_DEVICE, deviceConsent)
            }
            // Case C: Neither — no action
        }
        evictConsentCache(userId, deviceId)
    }

    private fun evictConsentCache(userId: UUID?, deviceId: String) {
        val cache = cacheManager.getCache("consent-mode") ?: return
        if (userId != null) cache.evict("u:$userId")
        cache.evict("d:$deviceId")
    }

    private fun writeMergeAudit(
        deviceId: String,
        userId: UUID,
        action: ConsentAuditAction,
        source: ConsentPreferences,
    ) {
        val now = Instant.now(clock) // F89: same instant for the whole batch.
        for (category in ConsentCategory.entries) {
            val decision = when (category) {
                ConsentCategory.FUNCTIONAL -> source.functional
                ConsentCategory.ANALYTICS -> source.analytics
                ConsentCategory.MARKETING -> source.marketing
            }
            if (decision != ConsentDecision.UNDECIDED) {
                auditRepo.save(
                    ConsentAuditEntry(
                        deviceId = deviceId,
                        userId = userId,
                        action = action,
                        category = category,
                        newDecision = decision,
                        consentVersion = source.consentVersion,
                        createdAt = now,
                    ),
                )
            }
        }
    }
}
