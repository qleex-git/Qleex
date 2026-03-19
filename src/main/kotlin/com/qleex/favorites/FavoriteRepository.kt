package com.qleex.favorites

import com.qleex.favorites.entity.Favorite
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.util.UUID

interface FavoriteRepository : JpaRepository<Favorite, UUID> {

    fun findAllByUserIdOrderByCreatedAtDesc(userId: UUID): List<Favorite>

    fun existsByUserIdAndMasterId(userId: UUID, masterId: UUID): Boolean

    fun deleteByUserIdAndMasterId(userId: UUID, masterId: UUID): Long

    fun countByUserId(userId: UUID): Long

    fun countByMasterId(masterId: UUID): Long

    @Query("SELECT f.master.id FROM Favorite f WHERE f.user.id = :userId")
    fun findMasterIdsByUserId(@Param("userId") userId: UUID): Set<UUID>
}
