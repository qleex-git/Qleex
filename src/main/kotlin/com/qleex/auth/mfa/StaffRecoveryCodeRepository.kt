package com.qleex.auth.mfa

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface StaffRecoveryCodeRepository : JpaRepository<StaffRecoveryCode, UUID> {
    fun findByCodeHash(codeHash: String): StaffRecoveryCode?
    fun countByUserIdAndUsedAtIsNull(userId: UUID): Long

    @Modifying
    @Query("DELETE FROM StaffRecoveryCode c WHERE c.userId = :userId")
    fun deleteAllByUserId(@Param("userId") userId: UUID): Int
}
