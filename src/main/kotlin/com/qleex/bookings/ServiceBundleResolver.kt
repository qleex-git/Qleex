package com.qleex.bookings

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterServiceRepository
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class ServiceBundleResolver(
    private val masterServiceRepository: MasterServiceRepository,
) {
    companion object {
        const val MAX_SERVICES_PER_BOOKING = 5
    }

    data class ServiceBundle(
        val services: List<MasterService>,
        val totalDurationSeconds: Long,
        val totalPriceKopecks: Int,
    )

    fun resolve(primaryServiceId: UUID, additionalServiceIds: List<UUID>?, masterId: UUID): ServiceBundle {
        val primary = masterServiceRepository.findByIdAndMasterId(primaryServiceId, masterId)
            ?: throw NotFoundException("Service not found for this master")
        if (!primary.isActive) throw BusinessRuleException("Service is not active")

        if (additionalServiceIds.isNullOrEmpty()) {
            return ServiceBundle(
                services = listOf(primary),
                totalDurationSeconds = primary.durationMinutes * 60L,
                totalPriceKopecks = primary.priceKopecks,
            )
        }

        val totalCount = 1 + additionalServiceIds.size
        if (totalCount > MAX_SERVICES_PER_BOOKING) {
            throw BusinessRuleException("Maximum $MAX_SERVICES_PER_BOOKING services per booking")
        }
        if (additionalServiceIds.contains(primaryServiceId)) {
            throw BusinessRuleException("Duplicate service in booking")
        }
        if (additionalServiceIds.toSet().size != additionalServiceIds.size) {
            throw BusinessRuleException("Duplicate services in booking")
        }

        val additional = additionalServiceIds.map { id ->
            val svc = masterServiceRepository.findByIdAndMasterId(id, masterId)
                ?: throw NotFoundException("Service $id not found for this master")
            if (!svc.isActive) throw BusinessRuleException("Service ${svc.name} is not active")
            svc
        }

        val all = listOf(primary) + additional
        return ServiceBundle(
            services = all,
            totalDurationSeconds = all.sumOf { it.durationMinutes } * 60L,
            totalPriceKopecks = all.sumOf { it.priceKopecks },
        )
    }

    fun resolveForSlots(serviceIds: List<UUID>, masterId: UUID): ServiceBundle {
        if (serviceIds.isEmpty()) throw BusinessRuleException("At least one serviceId is required")
        if (serviceIds.size > MAX_SERVICES_PER_BOOKING) {
            throw BusinessRuleException("Maximum $MAX_SERVICES_PER_BOOKING services per booking")
        }
        if (serviceIds.toSet().size != serviceIds.size) {
            throw BusinessRuleException("Duplicate services in booking")
        }
        val services = serviceIds.map { id ->
            val svc = masterServiceRepository.findByIdAndMasterId(id, masterId)
                ?: throw NotFoundException("Service $id not found for this master")
            if (!svc.isActive) throw BusinessRuleException("Service ${svc.name} is not active")
            svc
        }
        return ServiceBundle(
            services = services,
            totalDurationSeconds = services.sumOf { it.durationMinutes } * 60L,
            totalPriceKopecks = services.sumOf { it.priceKopecks },
        )
    }
}
