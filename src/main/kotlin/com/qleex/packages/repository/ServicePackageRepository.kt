package com.qleex.packages.repository

import com.qleex.packages.entity.ServicePackage
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface ServicePackageRepository : JpaRepository<ServicePackage, UUID> {
    fun findByMasterIdAndIsActiveTrueOrderBySortOrder(masterId: UUID): List<ServicePackage>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): ServicePackage?
    fun countByMasterIdAndIsActiveTrue(masterId: UUID): Long
}
