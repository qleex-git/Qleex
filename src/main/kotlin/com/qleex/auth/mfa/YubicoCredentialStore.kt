package com.qleex.auth.mfa

import com.yubico.webauthn.CredentialRepository
import com.yubico.webauthn.RegisteredCredential
import com.yubico.webauthn.data.PublicKeyCredentialDescriptor
import com.yubico.webauthn.data.ByteArray as YByteArray
import org.springframework.stereotype.Component
import java.nio.ByteBuffer
import java.util.Optional
import java.util.UUID

/**
 * Bridges Yubico's WebAuthn `CredentialRepository` to our JPA store. We use the staff user's UUID
 * as both the WebAuthn "username" (UUID string) and the user handle (16 raw UUID bytes) — staff
 * are always resolved by userId in the login + enrollment flows.
 */
@Component
class WebAuthnCredentialRepositoryImpl(
    private val credentials: WebAuthnCredentialRepository,
) : CredentialRepository {

    override fun getCredentialIdsForUsername(username: String): MutableSet<PublicKeyCredentialDescriptor> {
        val userId = parseUuid(username) ?: return mutableSetOf()
        return credentials.findAllByUserId(userId)
            .map { PublicKeyCredentialDescriptor.builder().id(YByteArray.fromBase64Url(it.credentialId)).build() }
            .toMutableSet()
    }

    override fun getUserHandleForUsername(username: String): Optional<YByteArray> =
        parseUuid(username)?.let { Optional.of(userHandle(it)) } ?: Optional.empty()

    override fun getUsernameForUserHandle(userHandle: YByteArray): Optional<String> =
        Optional.of(uuidFromHandle(userHandle).toString())

    override fun lookup(credentialId: YByteArray, userHandle: YByteArray): Optional<RegisteredCredential> {
        val cred = credentials.findByCredentialId(credentialId.base64Url) ?: return Optional.empty()
        return Optional.of(toRegistered(cred, userHandle))
    }

    override fun lookupAll(credentialId: YByteArray): MutableSet<RegisteredCredential> {
        val cred = credentials.findByCredentialId(credentialId.base64Url) ?: return mutableSetOf()
        return mutableSetOf(toRegistered(cred, userHandle(cred.userId)))
    }

    private fun toRegistered(c: WebAuthnCredential, handle: YByteArray): RegisteredCredential =
        RegisteredCredential.builder()
            .credentialId(YByteArray.fromBase64Url(c.credentialId))
            .userHandle(handle)
            .publicKeyCose(YByteArray(c.publicKeyCose))
            .signatureCount(c.signCount)
            .build()

    companion object {
        fun userHandle(userId: UUID): YByteArray {
            val bb = ByteBuffer.allocate(16)
            bb.putLong(userId.mostSignificantBits)
            bb.putLong(userId.leastSignificantBits)
            return YByteArray(bb.array())
        }

        fun uuidFromHandle(handle: YByteArray): UUID {
            val bb = ByteBuffer.wrap(handle.bytes)
            return UUID(bb.long, bb.long)
        }

        private fun parseUuid(s: String): UUID? = try { UUID.fromString(s) } catch (_: IllegalArgumentException) { null }
    }
}
