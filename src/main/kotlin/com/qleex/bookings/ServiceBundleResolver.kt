package com.qleex.bookings

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.entity.MasterService
import com.qleex.masters.entity.ServiceVariant
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.masters.repository.ServiceVariantRepository
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class ServiceBundleResolver(
    private val masterServiceRepository: MasterServiceRepository,
    private val serviceVariantRepository: ServiceVariantRepository,
) {
    companion object {
        const val MAX_SERVICES_PER_BOOKING = 5
    }

    data class ResolvedItem(
        val service: MasterService,
        val effectivePriceKopecks: Int,
        val effectiveDurationMinutes: Int,
        val variant: ServiceVariant?,
    )

    data class ServiceBundle(
        val services: List<MasterService>,
        val totalDurationSeconds: Long,
        val totalPriceKopecks: Int,
        val resolvedItems: List<ResolvedItem> = emptyList(),
    )

    fun resolve(
        primaryServiceId: UUID,
        additionalServiceIds: List<UUID>?,
        masterId: UUID,
        variantId: UUID? = null,
        additionalVariantIds: List<UUID?>? = null,
    ): ServiceBundle {
        val primary = masterServiceRepository.findByIdAndMasterId(primaryServiceId, masterId)
            ?: throw NotFoundException("Service not found for this master")
        if (!primary.isActive) throw BusinessRuleException("Service is not active")

        // Validate parallel array lengths
        if (!additionalVariantIds.isNullOrEmpty() && additionalServiceIds.isNullOrEmpty()) {
            throw BusinessRuleException("additionalVariantIds provided without additionalServiceIds")
        }
        if (!additionalVariantIds.isNullOrEmpty() && !additionalServiceIds.isNullOrEmpty() &&
            additionalVariantIds.size != additionalServiceIds.size) {
            throw BusinessRuleException("additionalVariantIds must match additionalServiceIds length")
        }

        if (additionalServiceIds.isNullOrEmpty()) {
            val resolved = resolveVariant(primary, variantId)
            return ServiceBundle(
                services = listOf(primary),
                totalDurationSeconds = resolved.effectiveDurationMinutes * 60L,
                totalPriceKopecks = resolved.effectivePriceKopecks,
                resolvedItems = listOf(resolved),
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

        val primaryResolved = resolveVariant(primary, variantId)

        val additionalResolved = additionalServiceIds.mapIndexed { index, id ->
            val svc = masterServiceRepository.findByIdAndMasterId(id, masterId)
                ?: throw NotFoundException("Service $id not found for this master")
            if (!svc.isActive) throw BusinessRuleException("Service ${svc.name} is not active")
            val addVarId = additionalVariantIds?.getOrNull(index)
            resolveVariant(svc, addVarId)
        }

        val allResolved = listOf(primaryResolved) + additionalResolved
        val allServices = allResolved.map { it.service }
        return ServiceBundle(
            services = allServices,
            totalDurationSeconds = allResolved.sumOf { it.effectiveDurationMinutes } * 60L,
            totalPriceKopecks = allResolved.sumOf { it.effectivePriceKopecks },
            resolvedItems = allResolved,
        )
    }

    fun resolveForSlots(
        serviceIds: List<UUID>,
        masterId: UUID,
        variantId: UUID? = null,
    ): ServiceBundle {
        if (serviceIds.isEmpty()) throw BusinessRuleException("At least one serviceId is required")
        if (serviceIds.size > MAX_SERVICES_PER_BOOKING) {
            throw BusinessRuleException("Maximum $MAX_SERVICES_PER_BOOKING services per booking")
        }
        if (serviceIds.toSet().size != serviceIds.size) {
            throw BusinessRuleException("Duplicate services in booking")
        }
        val resolvedItems = serviceIds.mapIndexed { index, id ->
            val svc = masterServiceRepository.findByIdAndMasterId(id, masterId)
                ?: throw NotFoundException("Service $id not found for this master")
            if (!svc.isActive) throw BusinessRuleException("Service ${svc.name} is not active")
            // For slot calculation: only first service can have variant override;
            // others use base/max-variant duration
            val vid = if (index == 0) variantId else null
            resolveVariantForSlots(svc, vid)
        }
        return ServiceBundle(
            services = resolvedItems.map { it.service },
            totalDurationSeconds = resolvedItems.sumOf { it.effectiveDurationMinutes } * 60L,
            totalPriceKopecks = resolvedItems.sumOf { it.effectivePriceKopecks },
            resolvedItems = resolvedItems,
        )
    }

    /**
     * Resolve variant for booking creation (strict):
     * 1. Service has active variants + variantId provided -> use variant price/duration
     * 2. Service has active variants + no variantId -> error: must pick variant
     * 3. Service has no active variants + variantId provided -> error: no variants exist
     * 4. Service has no active variants + no variantId -> use base service price/duration
     */
    private fun resolveVariant(service: MasterService, variantId: UUID?): ResolvedItem {
        val activeVariants = serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(service.id!!)
        val hasVariants = activeVariants.isNotEmpty()

        return when {
            hasVariants && variantId != null -> {
                val variant = activeVariants.find { it.id == variantId }
                    ?: throw NotFoundException("Variant not found for service ${service.name}")
                ResolvedItem(service, variant.priceKopecks, variant.durationMinutes, variant)
            }
            hasVariants && variantId == null -> {
                throw BusinessRuleException("Выберите вариант услуги «${service.name}»")
            }
            !hasVariants && variantId != null -> {
                throw BusinessRuleException("У услуги «${service.name}» нет вариантов")
            }
            else -> {
                ResolvedItem(service, service.priceKopecks, service.durationMinutes, null)
            }
        }
    }

    /**
     * Resolve variant for slot calculation (lenient):
     * If variantId provided -> use variant duration
     * If service has active variants + no variantId -> use MAX active variant duration (worst case)
     * If service has no active variants -> use base service duration
     */
    private fun resolveVariantForSlots(service: MasterService, variantId: UUID?): ResolvedItem {
        val activeVariants = serviceVariantRepository.findByServiceIdAndIsActiveTrueOrderBySortOrder(service.id!!)
        val hasVariants = activeVariants.isNotEmpty()

        return when {
            variantId != null -> {
                val variant = activeVariants.find { it.id == variantId }
                    ?: throw NotFoundException("Variant not found for service ${service.name}")
                ResolvedItem(service, variant.priceKopecks, variant.durationMinutes, variant)
            }
            hasVariants -> {
                val maxDuration = activeVariants.maxOf { it.durationMinutes }
                ResolvedItem(service, service.priceKopecks, maxDuration, null)
            }
            else -> {
                ResolvedItem(service, service.priceKopecks, service.durationMinutes, null)
            }
        }
    }
}
