package com.qleex.auth.otp

import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface OtpCodeRepository : JpaRepository<OtpCode, UUID> {

    fun findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
        identifier: String,
        type: OtpType,
    ): OtpCode?

    fun countByIdentifierAndTypeAndCreatedAtAfter(
        identifier: String,
        type: OtpType,
        since: Instant,
    ): Long

    fun findFirstByIdentifierAndTypeOrderByCreatedAtDesc(
        identifier: String,
        type: OtpType,
    ): OtpCode?
}
