package com.qleex.salons.repository

import com.qleex.salons.entity.Salon
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface SalonRepository : JpaRepository<Salon, UUID> {
    fun findByOwnerId(ownerId: UUID): Salon?
    fun findAllByIsActiveTrue(): List<Salon>
}
