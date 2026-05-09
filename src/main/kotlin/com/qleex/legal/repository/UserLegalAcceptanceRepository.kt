package com.qleex.legal.repository

import com.qleex.legal.entity.UserLegalAcceptance
import com.qleex.legal.enums.LegalDocumentType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface UserLegalAcceptanceRepository : JpaRepository<UserLegalAcceptance, UUID> {

    fun findByUserIdOrderByAcceptedAtDesc(userId: UUID): List<UserLegalAcceptance>

    /**
     * Active (not-withdrawn) acceptances for a user keyed by document type.
     * Used to compute `requiresReacceptance` — for each MANDATORY type we
     * need the latest active version the user accepted.
     */
    @Query(
        """
        SELECT a, d.type FROM UserLegalAcceptance a
        JOIN LegalDocument d ON d.id = a.documentId
        WHERE a.userId = :userId
          AND a.withdrawnAt IS NULL
        """,
    )
    fun findActiveByUserId(@Param("userId") userId: UUID): List<Array<Any>>

    /**
     * Fast path used by the `requiresReacceptance` check: latest active
     * acceptance per type. Result is the highest `documentVersion` the user
     * has actively accepted for the given type.
     */
    @Query(
        """
        SELECT MAX(a.documentVersion) FROM UserLegalAcceptance a
        JOIN LegalDocument d ON d.id = a.documentId
        WHERE a.userId = :userId
          AND a.withdrawnAt IS NULL
          AND d.type = :type
          AND d.locale = :locale
        """,
    )
    fun findHighestAcceptedVersion(
        @Param("userId") userId: UUID,
        @Param("type") type: LegalDocumentType,
        @Param("locale") locale: String,
    ): Int?
}
