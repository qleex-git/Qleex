package com.qleex.clientnotes

import com.qleex.clientnotes.entity.MasterTag
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface MasterTagRepository : JpaRepository<MasterTag, UUID> {
    fun findAllByMasterIdOrderBySortOrder(masterId: UUID): List<MasterTag>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): MasterTag?
    fun countByMasterId(masterId: UUID): Long
    fun existsByMasterIdAndName(masterId: UUID, name: String): Boolean

    /**
     * Race-free "create this tag unless it already exists", for the import path.
     *
     * The interactive API can read-then-insert because a human is behind it, but an import is a bulk
     * write that a master can legitimately run twice at once (two tabs, or a second file started
     * while the first is committing). Check-then-insert loses that race against
     * `master_tags_master_id_name_key`, and because the whole commit is ONE transaction the resulting
     * constraint violation would discard the entire import — not just the duplicate tag.
     *
     * Returns 1 when the row was inserted, 0 when it already existed. `id` and `created_at` come from
     * their column defaults.
     */
    @Modifying
    @Query(
        nativeQuery = true,
        value = """
            INSERT INTO master_tags (master_id, name, sort_order)
            VALUES (:masterId, :name, :sortOrder)
            ON CONFLICT (master_id, name) DO NOTHING
        """,
    )
    fun insertIfAbsent(
        @Param("masterId") masterId: UUID,
        @Param("name") name: String,
        @Param("sortOrder") sortOrder: Int,
    ): Int
}
