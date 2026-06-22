package com.qleex.inventory

import com.qleex.common.response.ApiResponse
import com.qleex.inventory.dto.InventoryItemDto
import com.qleex.inventory.dto.ServiceMaterialDto
import com.qleex.inventory.dto.SetServiceMaterialsDto
import com.qleex.inventory.dto.UpsertInventoryItemDto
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
