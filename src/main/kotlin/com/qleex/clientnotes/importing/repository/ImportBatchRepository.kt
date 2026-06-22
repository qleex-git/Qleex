package com.qleex.clientnotes.importing.repository

import com.qleex.clientnotes.importing.entity.ImportBatch
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ImportBatchRepository : JpaRepository<ImportBatch, UUID> {
    /** Ownership-scoped fetch for revert / status — a master may only touch their own batches. */
    fun findByIdAndMasterId(id: UUID, masterId: UUID): ImportBatch?
}
