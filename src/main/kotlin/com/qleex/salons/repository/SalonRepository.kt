package com.qleex.salons.repository

import com.qleex.salons.entity.Salon
import org.springframework.data.domain.Page
import org.springframework.data.domain.Pageable
import org.springframework.data.jpa.repository.JpaRepository
import java.time.Instant
import java.util.UUID

interface SalonRepository : JpaRepository<Salon, UUID> {
    fun findByOwnerId(ownerId: UUID): Salon?
    fun findAllByIsActiveTrue(): List<Salon>
    fun findAllByDeletionRequestedAtBeforeAndDeletionFinalizedAtIsNull(cutoff: Instant): List<Salon>
    fun findAllByNameContainingIgnoreCase(name: String, pageable: Pageable): Page<Salon>
}
