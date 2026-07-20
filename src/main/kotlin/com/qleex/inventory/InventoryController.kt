package com.qleex.inventory

import com.qleex.common.response.ApiResponse
import com.qleex.inventory.dto.AdjustStockDto
import com.qleex.inventory.dto.InventoryItemDto
import com.qleex.inventory.dto.ReceiveStockDto
import com.qleex.inventory.dto.RetailSaleDto
import com.qleex.inventory.dto.SellRetailDto
import com.qleex.inventory.dto.ServiceMaterialDto
import com.qleex.inventory.dto.SetServiceMaterialsDto
import com.qleex.inventory.dto.StockMovementDto
import com.qleex.inventory.dto.SupplierDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
import com.qleex.inventory.dto.UpsertSupplierDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** #11 Инкр.1 — master inventory materials + per-service BOM. Gated by app.inventory.enabled. */
@RestController
@RequestMapping("/api/v1/app/masters/me/inventory")
@PreAuthorize("hasRole('MASTER')")
class InventoryController(
    private val inventoryService: InventoryService,
) {

    @GetMapping("/items")
    fun listItems(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<InventoryItemDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.listItems(user)))

    @PostMapping("/items")
    fun createItem(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpsertInventoryItemDto,
    ): ResponseEntity<ApiResponse<InventoryItemDto>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.createItem(user, dto)))

    @PutMapping("/items/{id}")
    fun updateItem(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpsertInventoryItemDto,
    ): ResponseEntity<ApiResponse<InventoryItemDto>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.updateItem(user, id, dto)))

    @DeleteMapping("/items/{id}")
    fun deleteItem(@AuthenticationPrincipal user: User, @PathVariable id: UUID): ResponseEntity<ApiResponse<Nothing?>> {
        inventoryService.deleteItem(user, id)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @PostMapping("/items/{id}/receive")
    fun receiveStock(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: ReceiveStockDto,
    ): ResponseEntity<ApiResponse<InventoryItemDto>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.receiveStock(user, id, dto)))

    @PostMapping("/items/{id}/adjust")
    fun adjustStock(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: AdjustStockDto,
    ): ResponseEntity<ApiResponse<InventoryItemDto>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.adjustStock(user, id, dto)))

    @PostMapping("/items/{id}/sell")
    fun sellRetail(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: SellRetailDto,
    ): ResponseEntity<ApiResponse<RetailSaleDto>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.sellRetail(user, id, dto)))

    @GetMapping("/sales")
    fun listSales(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<RetailSaleDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.listSales(user)))

    @GetMapping("/movements")
    fun listMovements(
        @AuthenticationPrincipal user: User,
        @RequestParam(required = false) itemId: UUID?,
    ): ResponseEntity<ApiResponse<List<StockMovementDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.listMovements(user, itemId)))

    @GetMapping("/low-stock")
    fun lowStock(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<InventoryItemDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.lowStockItems(user)))

    @GetMapping("/attention")
    fun attention(
        @AuthenticationPrincipal user: User,
        @RequestParam(defaultValue = "30") expiryDays: Long,
    ): ResponseEntity<ApiResponse<List<InventoryItemDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.attentionItems(user, expiryDays)))

    @GetMapping("/suppliers")
    fun listSuppliers(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<SupplierDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.listSuppliers(user)))

    @PostMapping("/suppliers")
    fun createSupplier(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpsertSupplierDto,
    ): ResponseEntity<ApiResponse<SupplierDto>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.createSupplier(user, dto)))

    @PutMapping("/suppliers/{id}")
    fun updateSupplier(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: UpsertSupplierDto,
    ): ResponseEntity<ApiResponse<SupplierDto>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.updateSupplier(user, id, dto)))

    @DeleteMapping("/suppliers/{id}")
    fun deleteSupplier(@AuthenticationPrincipal user: User, @PathVariable id: UUID): ResponseEntity<ApiResponse<Nothing?>> {
        inventoryService.deleteSupplier(user, id)
        return ResponseEntity.ok(ApiResponse.success(null))
    }

    @GetMapping("/suppliers/{id}/purchases")
    fun supplierPurchases(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<List<StockMovementDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.supplierPurchases(user, id)))

    @GetMapping("/services/{serviceId}/materials")
    fun getServiceMaterials(
        @AuthenticationPrincipal user: User,
        @PathVariable serviceId: UUID,
    ): ResponseEntity<ApiResponse<List<ServiceMaterialDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.getServiceMaterials(user, serviceId)))

    @PutMapping("/services/{serviceId}/materials")
    fun setServiceMaterials(
        @AuthenticationPrincipal user: User,
        @PathVariable serviceId: UUID,
        @Valid @RequestBody dto: SetServiceMaterialsDto,
    ): ResponseEntity<ApiResponse<List<ServiceMaterialDto>>> =
        ResponseEntity.ok(ApiResponse.success(inventoryService.setServiceMaterials(user, serviceId, dto)))
}
