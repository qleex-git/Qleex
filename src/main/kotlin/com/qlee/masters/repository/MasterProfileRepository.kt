package com.qlee.masters.repository

import com.qlee.masters.entity.MasterProfile
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface MasterProfileRepository : JpaRepository<MasterProfile, UUID> {
    fun findByUserId(userId: UUID): MasterProfile?
    fun findAllByIsActiveTrue(): List<MasterProfile>
    fun findAllByIsActiveTrueAndCityIgnoreCase(city: String): List<MasterProfile>
    fun findAllByIsActiveTrueAndSalonId(salonId: UUID): List<MasterProfile>
    fun countBySalonId(salonId: UUID): Int
}
