package com.qleex.packages

import com.qleex.common.response.ApiResponse
import com.qleex.packages.dto.ClientPackageDto
import com.qleex.packages.dto.CreateServicePackageDto
import com.qleex.packages.dto.ServicePackageDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
class PackageController(private val packageService: PackageService) {

    // Master CRUD
    @PostMapping("/api/v1/app/masters/me/packages")
    @PreAuthorize("hasRole('MASTER')")
    fun create(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: CreateServicePackageDto,
    ): ResponseEntity<ApiResponse<ServicePackageDto>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(packageService.createPackage(user, dto)))

    @PutMapping("/api/v1/app/masters/me/packages/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun update(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
        @Valid @RequestBody dto: CreateServicePackageDto,
    ): ResponseEntity<ApiResponse<ServicePackageDto>> =
        ResponseEntity.ok(ApiResponse.success(packageService.updatePackage(user, id, dto)))

    @DeleteMapping("/api/v1/app/masters/me/packages/{id}")
    @PreAuthorize("hasRole('MASTER')")
    fun delete(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        packageService.deletePackage(user, id)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/api/v1/app/masters/me/packages")
    @PreAuthorize("hasRole('MASTER')")
    fun myMasterPackages(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<ServicePackageDto>>> =
        ResponseEntity.ok(ApiResponse.success(packageService.myMasterPackages(user)))

    // Client
    @PostMapping("/api/v1/app/packages/{packageId}/purchase")
    fun purchase(
        @AuthenticationPrincipal user: User,
        @PathVariable packageId: UUID,
    ): ResponseEntity<ApiResponse<ClientPackageDto>> =
        ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(packageService.purchasePackage(user, packageId)))

    @GetMapping("/api/v1/app/packages")
    fun myPackages(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<List<ClientPackageDto>>> =
        ResponseEntity.ok(ApiResponse.success(packageService.myPackages(user)))

    @GetMapping("/api/v1/app/packages/{id}")
    fun getPackage(
        @AuthenticationPrincipal user: User,
        @PathVariable id: UUID,
    ): ResponseEntity<ApiResponse<ClientPackageDto>> =
        ResponseEntity.ok(ApiResponse.success(packageService.getPackage(user, id)))

    // Public
    @GetMapping("/api/v1/public/masters/{masterId}/packages")
    fun publicPackages(@PathVariable masterId: UUID): ResponseEntity<ApiResponse<List<ServicePackageDto>>> =
        ResponseEntity.ok(ApiResponse.success(packageService.listForMaster(masterId)))
}
