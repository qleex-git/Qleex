package com.qleex.packages.dto

import com.qleex.packages.entity.ClientPackage
import com.qleex.packages.entity.ServicePackage
import com.qleex.packages.enums.ClientPackageStatus
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class ServicePackageDto(
    val id: UUID,
    val serviceId: UUID,
    val serviceTitle: String,
    val name: String,
    val description: String?,
    val sessionsTotal: Int,
    val price: Int,
    val pricePerSession: Int,
    val validDays: Int,
    val active: Boolean,
) {
    companion object {
        fun from(sp: ServicePackage) = ServicePackageDto(
            id = sp.id!!,
            serviceId = sp.service.id!!,
            serviceTitle = sp.service.name,
            name = sp.name,
            description = sp.description,
            sessionsTotal = sp.sessionsTotal,
            price = (sp.priceKopecks / 100).toInt(),
            pricePerSession = (sp.priceKopecks / 100 / sp.sessionsTotal).toInt(),
            validDays = sp.validDays,
            active = sp.isActive,
        )
    }
}

data class ClientPackageDto(
    val id: UUID,
    val packageName: String,
    val serviceTitle: String,
    val masterName: String,
    val sessionsTotal: Int,
    val sessionsRemaining: Int,
    val status: ClientPackageStatus,
    val expiresAt: Instant,
    val purchasedAt: Instant,
) {
    companion object {
        fun from(cp: ClientPackage) = ClientPackageDto(
            id = cp.id!!,
            packageName = cp.packageDef.name,
            serviceTitle = cp.service.name,
            masterName = cp.master.displayName,
            sessionsTotal = cp.sessionsTotal,
            sessionsRemaining = cp.sessionsRemaining,
            status = cp.status,
            expiresAt = cp.expiresAt,
            purchasedAt = cp.purchasedAt,
        )
    }
}

data class CreateServicePackageDto(
    @field:NotNull val serviceId: UUID,
    @field:NotBlank @field:Size(max = 100) val name: String,
    @field:Size(max = 500) val description: String? = null,
    @field:Min(2) @field:Max(50) val sessionsTotal: Int,
    @field:Min(1) val price: Int,
    @field:Min(7) @field:Max(365) val validDays: Int,
)
