package com.qleex.legal.repository

import com.qleex.legal.entity.LegalDocument
import com.qleex.legal.enums.LegalDocumentType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface LegalDocumentRepository : JpaRepository<LegalDocument, UUID> {

    /**
     * Latest non-deprecated row per (type, locale). Drives `LegalDocumentService.getCurrentDocuments`
     * and the registration-form fetch.
     */
    @Query(
        """
        SELECT d FROM LegalDocument d
        WHERE d.deprecatedAt IS NULL
          AND d.locale = :locale
        ORDER BY d.type, d.version DESC
        """,
    )
    fun findCurrentByLocale(@Param("locale") locale: String): List<LegalDocument>

    /**
     * Lookup by type + locale, newest first. Used during admin operations
     * (publish a new version) and during re-acceptance checks.
     */
    fun findByTypeAndLocaleOrderByVersionDesc(
        type: LegalDocumentType,
        locale: String,
    ): List<LegalDocument>

    /**
     * Single current row for a given (type, locale). `null` if no document
     * has been published yet — startup-time bootstrap path will seed.
     */
    @Query(
        """
        SELECT d FROM LegalDocument d
        WHERE d.type = :type
          AND d.locale = :locale
          AND d.deprecatedAt IS NULL
        ORDER BY d.version DESC
        LIMIT 1
        """,
    )
    fun findCurrent(
        @Param("type") type: LegalDocumentType,
        @Param("locale") locale: String,
    ): LegalDocument?
}
