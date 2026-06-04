package com.qleex.auth.mfa

import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface WebAuthnCredentialRepository : JpaRepository<WebAuthnCredential, UUID> {
    fun findAllByUserId(userId: UUID): List<WebAuthnCredential>
    fun findByCredentialId(credentialId: String): WebAuthnCredential?
    fun countByUserId(userId: UUID): Long
    fun deleteByIdAndUserId(id: UUID, userId: UUID): Int
}
