package com.qleex.auth.mfa

import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface StaffRecoveryCodeRepository : JpaRepository<StaffRecoveryCode, UUID> {
    // PESSIMISTIC_WRITE (SELECT … FOR UPDATE) serialises concurrent consumes of the SAME code:
    // without it two requests both read used_at=null and both succeed (lost-update TOCTOU). The
    // UNIQUE(code_hash) constraint only guards inserts, not this read-check-update on an existing row.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    fun findByCodeHash(codeHash: String): StaffRecoveryCode?
    fun countByUserIdAndUsedAtIsNull(userId: UUID): Long

    @Modifying
    @Query("DELETE FROM StaffRecoveryCode c WHERE c.userId = :userId")
    fun deleteAllByUserId(@Param("userId") userId: UUID): Int
}
