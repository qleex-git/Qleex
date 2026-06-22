package com.qleex.clientnotes.importing.repository

import com.qleex.clientnotes.importing.entity.ImportedVisit
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ImportedVisitRepository : JpaRepository<ImportedVisit, UUID> {
    fun findAllByImportBatchId(importBatchId: UUID): List<ImportedVisit>
    /** Distinct client ids touched by a batch — the revert candidate set (stubs to maybe delete). */
    fun findAllByImportBatchIdOrderByCreatedAtAsc(importBatchId: UUID): List<ImportedVisit>
}
