package com.qleex.masters.repository

import com.qleex.masters.entity.MasterSlugHistory
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterSlugHistoryRepository : JpaRepository<MasterSlugHistory, UUID> {
    fun findBySlugAndActiveTrue(slug: String): MasterSlugHistory?
    fun existsBySlug(slug: String): Boolean
    fun existsBySlugAndMasterId(slug: String, masterId: UUID): Boolean
}
