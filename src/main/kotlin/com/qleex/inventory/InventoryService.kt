package com.qleex.inventory

import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.inventory.dto.InventoryItemDto
import com.qleex.inventory.dto.ServiceMaterialDto
import com.qleex.inventory.dto.SetServiceMaterialsDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
import com.qleex.inventory.entity.InventoryItem
import com.qleex.inventory.entity.ServiceMaterial
import com.qleex.inventory.repository.InventoryItemRepository
import com.qleex.inventory.repository.ServiceMaterialRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/**
 * #11 Инкр.1 — master-facing CRUD for inventory materials + per-service Bill-of-Materials.
 * Everything is master-scoped (a master only ever sees/edits their own items and their own services'
 * BOMs) and gated by [InventoryProperties.enabled] (404 when off). No deduction here — that's Инкр.2.
 */
@Service
class InventoryService(
    private val itemRepository: InventoryItemRepository,
    private val materialRepository: ServiceMaterialRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val properties: InventoryProperties,
) {

    @Transactional(readOnly = true)
    fun listItems(user: User): List<InventoryItemDto> =
        itemRepository.findAllByMasterIdAndIsActiveTrueOrderByNameAsc(masterId(user))
            .map { InventoryItemDto.from(it) }

    @Transactional
    fun createItem(user: User, dto: UpsertInventoryItemDto): InventoryItemDto {
        val master = masterProfile(user)
        val saved = itemRepository.save(
            InventoryItem(
                master = master,
                name = dto.name.trim(),
                unit = dto.unit.trim(),
                unitCostKopecks = dto.unitCostKopecks,
                stockMilliunits = dto.stockMilliunits,
                lowStockThresholdMilliunits = dto.lowStockThresholdMilliunits,
            ),
        )
        return InventoryItemDto.from(saved)
    }

    @Transactional
    fun updateItem(user: User, id: UUID, dto: UpsertInventoryItemDto): InventoryItemDto {
        val item = ownedItem(id, masterId(user))
        item.name = dto.name.trim()
        item.unit = dto.unit.trim()
        item.unitCostKopecks = dto.unitCostKopecks
        item.stockMilliunits = dto.stockMilliunits
        item.lowStockThresholdMilliunits = dto.lowStockThresholdMilliunits
        return InventoryItemDto.from(itemRepository.save(item))
    }

    @Transactional
    fun deleteItem(user: User, id: UUID) {
        // Soft delete — keeps the record (and any BOM/consumption references) intact.
        val item = ownedItem(id, masterId(user))
        item.isActive = false
        itemRepository.save(item)
    }

    @Transactional(readOnly = true)
    fun getServiceMaterials(user: User, serviceId: UUID): List<ServiceMaterialDto> {
        ownedService(serviceId, masterId(user))
        return materialRepository.findAllByServiceIdWithItem(serviceId).map { ServiceMaterialDto.from(it) }
    }

    @Transactional
    fun setServiceMaterials(user: User, serviceId: UUID, dto: SetServiceMaterialsDto): List<ServiceMaterialDto> {
        val master = masterProfile(user)
        val service = ownedService(serviceId, master.id!!)
        // Resolve + ownership-check each referenced item; dedupe by item (last quantity wins) so a
        // duplicate line can't violate uq_service_materials_service_item on re-insert.
        val byItem: Map<UUID, Pair<InventoryItem, Long>> = dto.materials.associate { line ->
            val item = ownedItem(line.inventoryItemId, master.id!!) {
                BusinessRuleException("Материал не найден или не принадлежит вам")
            }
            line.inventoryItemId to (item to line.quantityMilliunits)
        }
        materialRepository.deleteAllByServiceId(serviceId)
        // Flush the DELETE before the re-inserts — without this, Hibernate orders INSERTs by entity type
        // and can run them before the bulk DELETE, violating uq_service_materials_service_item.
        materialRepository.flush()
        byItem.values.forEach { (item, qty) ->
            materialRepository.save(ServiceMaterial(service = service, inventoryItem = item, quantityMilliunits = qty))
        }
        return materialRepository.findAllByServiceIdWithItem(serviceId).map { ServiceMaterialDto.from(it) }
    }

    private fun masterProfile(user: User): MasterProfile {
        if (!properties.enabled) throw notFound()
        return masterProfileRepository.findByUserId(requireNotNull(user.id)) ?: throw notFound()
    }

    private fun masterId(user: User): UUID = masterProfile(user).id!!

    private fun ownedItem(id: UUID, masterId: UUID, onMissing: () -> RuntimeException = { notFound() }): InventoryItem =
        itemRepository.findByIdAndMasterId(id, masterId) ?: throw onMissing()

    private fun ownedService(serviceId: UUID, masterId: UUID): MasterService =
        // Ownership-scoped query — avoids a LAZY `service.master` proxy traversal that can throw outside
        // the session and costs an extra round-trip.
        masterServiceRepository.findByIdAndMasterId(serviceId, masterId) ?: throw notFound()

    private fun notFound() = NotFoundException("Материал не найден")
}
