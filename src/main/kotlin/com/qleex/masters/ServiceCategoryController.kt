package com.qleex.masters

import com.qleex.common.response.ApiResponse
import com.qleex.masters.enums.ServiceCategory
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

data class ServiceCategoryDto(
    val id: String,
    val name: String,
    val order: Int,
)

@RestController
class ServiceCategoryController {

    private val categories = ServiceCategory.entries
        .sortedBy { it.sortOrder }
        .map { ServiceCategoryDto(id = it.name, name = it.displayName, order = it.sortOrder) }

    @GetMapping("/api/v1/public/service-categories")
    fun listCategories(): ResponseEntity<ApiResponse<List<ServiceCategoryDto>>> =
        ResponseEntity.ok(ApiResponse.success(categories))
}
