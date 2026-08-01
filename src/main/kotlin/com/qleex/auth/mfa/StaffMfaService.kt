package com.qleex.auth.mfa

import com.qleex.audit.AuditService
import com.yubico.webauthn.AssertionRequest
import com.yubico.webauthn.FinishAssertionOptions
import com.yubico.webauthn.FinishRegistrationOptions
import com.yubico.webauthn.RelyingParty
import com.yubico.webauthn.StartAssertionOptions
import com.yubico.webauthn.StartRegistrationOptions
import com.yubico.webauthn.data.AuthenticatorSelectionCriteria
import com.yubico.webauthn.data.PublicKeyCredentialCreationOptions
import com.yubico.webauthn.data.ResidentKeyRequirement
import com.yubico.webauthn.data.UserIdentity
import com.yubico.webauthn.data.UserVerificationRequirement
import com.yubico.webauthn.exception.AssertionFailedException
import com.yubico.webauthn.exception.InvalidSignatureCountException
import com.yubico.webauthn.exception.RegistrationFailedException
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

/**
 * Staff WebAuthn/passkey enrollment + assertion + recovery codes. Ceremony challenges live in
 * Redis single-use (deleted on consume; last-write-wins for concurrent attempts). signCount
 * regression ⇒ clone suspected (audited). Recovery codes are ≥80-bit, SHA-256 at rest, single-use.
 */
@Service
class StaffMfaService(
    private val rp: RelyingParty,
    private val credentials: WebAuthnCredentialRepository,
    private val recoveryCodes: StaffRecoveryCodeRepository,
    private val userRepository: com.qleex.users.repository.UserRepository,
    private val userAuthIdentityRepository: com.qleex.users.repository.UserAuthIdentityRepository,
    private val lifecycleEmailService: com.qleex.notifications.transport.LifecycleEmailService,
    private val appUrlProperties: com.qleex.common.config.AppUrlProperties,
    private val redis: StringRedisTemplate,
    private val props: WebAuthnProperties,
    private val auditService: AuditService,
    private val meterRegistry: MeterRegistry,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(StaffMfaService::class.java)
    private val secureRandom = SecureRandom()

    fun isEnrolled(userId: UUID): Boolean = credentials.countByUserId(userId) > 0

    fun listCredentials(userId: UUID): List<WebAuthnCredential> = credentials.findAllByUserId(userId)

    // ─── Registration ───────────────────────────────────────────────────────

    /** Returns the browser `navigator.credentials.create` JSON; stashes the request in Redis. */
    fun startRegistration(userId: UUID, displayName: String): String {
        val options = rp.startRegistration(
            StartRegistrationOptions.builder()
                .user(
                    UserIdentity.builder()
                        .name(userId.toString())
                        .displayName(displayName)
                        .id(YubicoCredentialStore.userHandle(userId))
                        .build(),
                )
                .authenticatorSelection(
                    AuthenticatorSelectionCriteria.builder()
                        .residentKey(ResidentKeyRequirement.PREFERRED)
                        .userVerification(UserVerificationRequirement.PREFERRED)
                        .build(),
                )
                .build(),
        )
        redis.opsForValue().set(regKey(userId), options.toJson(), Duration.ofSeconds(props.challengeTtlSeconds))
        return options.toCredentialsCreateJson()
    }

    @Transactional
    fun finishRegistration(userId: UUID, responseJson: String, label: String?) {
        val stored = redis.opsForValue().getAndDelete(regKey(userId))
            ?: throw BadCredentialsException("Регистрация passkey истекла, начните заново")
        val request = PublicKeyCredentialCreationOptions.fromJson(stored)
        // Parse the client JSON first so a malformed body fails as 400 (BadCredentials), not 500.
        val parsed = try {
            com.yubico.webauthn.data.PublicKeyCredential.parseRegistrationResponseJson(responseJson)
        } catch (e: IOException) {
            log.warn("Malformed registration JSON for userId={}: {}", userId, e.message)
            throw BadCredentialsException("Не удалось зарегистрировать passkey")
        }
        val result = try {
            rp.finishRegistration(
                FinishRegistrationOptions.builder()
                    .request(request)
                    .response(parsed)
                    .build(),
            )
        } catch (e: RegistrationFailedException) {
            // Only the expected validation-failure path is masked as bad-credentials; infra errors
            // (DB, NPE) propagate as 500 so they aren't silently swallowed as "bad passkey".
            log.warn("WebAuthn registration failed for userId={}: {}", userId, e.message)
            throw BadCredentialsException("Не удалось зарегистрировать passkey")
        }
        credentials.save(
            WebAuthnCredential(
                userId = userId,
                credentialId = result.keyId.id.base64Url,
                publicKeyCose = result.publicKeyCose.bytes,
                signCount = result.signatureCount,
                transports = result.keyId.transports.orElse(null)?.joinToString(",") { it.id },
                aaguid = result.aaguid.hex,
                label = label?.take(60),
                createdAt = Instant.now(clock),
            ),
        )
        // First passkey clears the soft re-enroll prompt.
        userRepository.findById(userId).ifPresent { if (it.mustReenrollMfa) { it.mustReenrollMfa = false; userRepository.save(it) } }
        auditService.log(action = "STAFF_MFA_REGISTERED", actorId = userId, entityType = "AUTH")
        meterRegistry.counter("auth.staff_webauthn", "stage", "registered").increment()
        alertOwner(userId, "Добавлен passkey")
    }

    // ─── Assertion (login + step-up) ─────────────────────────────────────────

    /** Returns the browser `navigator.credentials.get` JSON; stashes the request in Redis. */
    fun startAssertion(userId: UUID): String {
        if (!isEnrolled(userId)) throw BadCredentialsException("Нет зарегистрированных passkey")
        val request = rp.startAssertion(StartAssertionOptions.builder().username(userId.toString()).build())
        redis.opsForValue().set(asrtKey(userId), request.toJson(), Duration.ofSeconds(props.challengeTtlSeconds))
        return request.toCredentialsGetJson()
    }

    /** Verifies the assertion. Throws BadCredentials on failure; audits a suspected clone. */
    @Transactional
    fun finishAssertion(userId: UUID, responseJson: String) {
        val stored = redis.opsForValue().getAndDelete(asrtKey(userId))
            ?: throw BadCredentialsException("Сессия passkey истекла, начните заново")
        val request = AssertionRequest.fromJson(stored)
        // Parse the client JSON first so a malformed body fails as 400 (BadCredentials), not 500.
        val parsed = try {
            com.yubico.webauthn.data.PublicKeyCredential.parseAssertionResponseJson(responseJson)
        } catch (e: IOException) {
            log.warn("Malformed assertion JSON for userId={}: {}", userId, e.message)
            throw BadCredentialsException("Проверка passkey не пройдена")
        }
        val result = try {
            rp.finishAssertion(
                FinishAssertionOptions.builder()
                    .request(request)
                    .response(parsed)
                    .build(),
            )
        } catch (e: InvalidSignatureCountException) {
            // RelyingParty.validateSignatureCounter (default on) throws THIS typed subclass on a
            // counter regression → a cloned authenticator. Typed catch (not message-sniffing) so a
            // library wording change can't silently disable clone detection.
            auditService.log(action = "STAFF_WEBAUTHN_CLONE_SUSPECTED", actorId = userId, entityType = "AUTH")
            meterRegistry.counter("auth.staff_webauthn", "stage", "clone_suspected").increment()
            meterRegistry.counter("auth.staff_webauthn", "stage", "failed").increment()
            throw BadCredentialsException("Проверка passkey не пройдена")
        } catch (e: AssertionFailedException) {
            meterRegistry.counter("auth.staff_webauthn", "stage", "failed").increment()
            throw BadCredentialsException("Проверка passkey не пройдена")
        }
        if (!result.isSuccess) {
            meterRegistry.counter("auth.staff_webauthn", "stage", "failed").increment()
            throw BadCredentialsException("Проверка passkey не пройдена")
        }
        // Bump the stored sign count + last-used so the next assertion's monotonicity check is current.
        credentials.findByCredentialId(result.credentialId.base64Url)?.let { c ->
            c.signCount = result.signatureCount
            c.lastUsedAt = Instant.now(clock)
            credentials.save(c)
        }
        meterRegistry.counter("auth.staff_webauthn", "stage", "verified").increment()
    }

    // ─── Credential management ───────────────────────────────────────────────

    /** Removes a credential; returns true if it was the user's LAST passkey (caller sets re-enroll). */
    @Transactional
    fun removeCredential(userId: UUID, credentialRowId: UUID): Boolean {
        val deleted = credentials.deleteByIdAndUserId(credentialRowId, userId)
        if (deleted == 0) throw BadCredentialsException("Passkey не найден")
        auditService.log(action = "STAFF_MFA_REMOVED", actorId = userId, entityType = "AUTH")
        meterRegistry.counter("auth.staff_webauthn", "stage", "removed").increment()
        val wasLast = credentials.countByUserId(userId) == 0L
        // Removing the last passkey reverts the user to OTP-base — prompt a fresh enrollment.
        if (wasLast) userRepository.findById(userId).ifPresent { it.mustReenrollMfa = true; userRepository.save(it) }
        alertOwner(userId, "Удалён passkey")
        return wasLast
    }

    // ─── Recovery codes ──────────────────────────────────────────────────────

    /** Generates a fresh set of 10 one-time recovery codes (raw shown once), replacing any prior. */
    @Transactional
    fun generateRecoveryCodes(userId: UUID): List<String> {
        recoveryCodes.deleteAllByUserId(userId)
        val now = Instant.now(clock)
        val raw = (1..10).map { newRecoveryCode() }
        raw.forEach { recoveryCodes.save(StaffRecoveryCode(userId = userId, codeHash = sha256(normalize(it)), createdAt = now)) }
        auditService.log(action = "STAFF_RECOVERY_CODES_GENERATED", actorId = userId, entityType = "AUTH")
        alertOwner(userId, "Перевыпущены коды восстановления")
        return raw
    }

    /**
     * Best-effort security alert to the account owner that an MFA factor changed (guardrail #3 —
     * factor changes are privileged events). Reuses the password-changed security template. A
     * Postbox blip must never break the factor-change flow, so failures are swallowed (logged).
     */
    private fun alertOwner(userId: UUID, action: String) {
        val user = userRepository.findById(userId).orElse(null) ?: return
        val email = userAuthIdentityRepository.findAllByUserId(userId)
            .firstOrNull { it.provider == com.qleex.users.enums.AuthProvider.EMAIL && it.verified }
            ?.providerUserId ?: return
        runCatching {
            lifecycleEmailService.sendPasswordChanged(
                to = email,
                locale = user.preferredLanguage.toLocale(),
                changedAt = Instant.now(clock),
                requesterContext = action,
                recoveryUrl = appUrlProperties.clientUrl("/auth/recover"),
                // Аудит 2026-08-01: без аудитории сотруднику уходил клиентский шаблон.
                audience = com.qleex.auth.StaffAudience.fromRole(user.role),
            )
        }.onFailure { log.warn("Failed to send MFA-change alert for userId={}", userId, it) }
    }

    /** Consumes a recovery code (single-use); returns true on success. */
    @Transactional
    fun consumeRecoveryCode(userId: UUID, rawCode: String): Boolean {
        val row = recoveryCodes.findByCodeHash(sha256(normalize(rawCode))) ?: return false
        if (row.userId != userId || row.usedAt != null) return false
        row.usedAt = Instant.now(clock)
        recoveryCodes.save(row)
        meterRegistry.counter("auth.staff_webauthn", "stage", "recovery_used").increment()
        return true
    }

    private fun newRecoveryCode(): String {
        // 10 random bytes = 80 bits, hex-encoded. Hex is injective (no base64 alphabet-collision that
        // would shrink the real search space below 80 bits); grouped 5+5+5+5 for readability.
        val bytes = ByteArray(10).also { secureRandom.nextBytes(it) }
        val hex = bytes.joinToString("") { "%02x".format(it) } // 20 lowercase hex chars
        return hex.chunked(5).joinToString("-")
    }

    private fun normalize(code: String): String = code.replace("-", "").trim().lowercase()

    private fun sha256(s: String): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

    private fun regKey(userId: UUID) = "mfa:reg:$userId"
    private fun asrtKey(userId: UUID) = "mfa:asrt:$userId"
}
