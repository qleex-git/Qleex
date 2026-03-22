package com.qleex.packages.repository

import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.enums.ClientPackageStatus
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant
import java.util.UUID

interface ClientPackageRepository : JpaRepository<ClientPackage, UUID> {
    fun findByClientIdAndStatusOrderByExpiresAtAsc(clientId: UUID, status: ClientPackageStatus): List<ClientPackage>

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT cp FROM ClientPackage cp WHERE cp.id = :id")
    fun findByIdForUpdate(@Param("id") id: UUID): ClientPackage?

    @Query("SELECT cp FROM ClientPackage cp WHERE cp.status = :status AND cp.expiresAt < :now")
    fun findExpired(@Param("status") status: ClientPackageStatus, @Param("now") now: Instant): List<ClientPackage>

    fun findByClientIdAndMasterIdAndServiceIdAndStatus(
        clientId: UUID, masterId: UUID, serviceId: UUID, status: ClientPackageStatus,
    ): List<ClientPackage>
}
