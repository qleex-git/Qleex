package com.qleex.auth.mfa

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * A registered WebAuthn/passkey credential for a staff user (V76). The raw credential is never
 * stored — only its public key (COSE) + the credential handle. [signCount] backs clone detection
 * (see StaffMfaService: both 0 ⇒ ok for synced platform passkeys; stored>0 and new<=stored ⇒
 * suspected clone). Once a user has ≥1 row the server requires WebAuthn/recovery (sticky policy).
 */
@Entity
@Table(name = "webauthn_credentials")
class WebAuthnCredential(
    @Column(name = "user_id", nullable = false)
    val userId: UUID,

    /** WebAuthn credential handle, base64url. Unique. */
    @Column(name = "credential_id", nullable = false)
    val credentialId: String,

    @Column(name = "public_key_cose", nullable = false)
    val publicKeyCose: ByteArray,

    @Column(name = "sign_count", nullable = false)
    var signCount: Long = 0,

    /** CSV of authenticator transports (internal,hybrid,usb,nfc,ble). */
    @Column(name = "transports")
    val transports: String? = null,

    @Column(name = "aaguid")
    val aaguid: String? = null,

    @Column(name = "label")
    var label: String? = null,

    @Column(name = "created_at", nullable = false, updatable = false)
    val createdAt: Instant,

    @Column(name = "last_used_at")
    var lastUsedAt: Instant? = null,

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    val id: UUID? = null,
)
