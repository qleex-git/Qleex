package com.qleex.auth.otp

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface OtpCodeRepository : JpaRepository<OtpCode, UUID> {

    fun findFirstByIdentifierAndTypeAndVerifiedAtIsNullOrderByCreatedAtDesc(
        identifier: String,
        type: OtpType,
    ): OtpCode?

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OtpCode o WHERE o.identifier = :identifier AND o.type = :type AND o.verifiedAt IS NULL ORDER BY o.createdAt DESC LIMIT 1")
    fun findLatestUnverifiedForUpdate(
        @Param("identifier") identifier: String,
        @Param("type") type: OtpType,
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
