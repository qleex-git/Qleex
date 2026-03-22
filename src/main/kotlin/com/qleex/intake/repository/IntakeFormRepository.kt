package com.qleex.intake.repository

import com.qleex.intake.entity.IntakeForm
import org.springframework.data.jpa.repository.JpaRepository
import java.util.UUID

interface IntakeFormRepository : JpaRepository<IntakeForm, UUID> {
    fun findByServiceIdAndIsActiveTrue(serviceId: UUID): IntakeForm?
    fun findByMasterIdAndIsActiveTrue(masterId: UUID): List<IntakeForm>
    fun findByIdAndMasterId(id: UUID, masterId: UUID): IntakeForm?
    fun findAllByServiceIdInAndIsActiveTrue(serviceIds: Collection<UUID>): List<IntakeForm>
}
