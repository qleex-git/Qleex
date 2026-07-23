package com.qleex.masters

import com.qleex.common.response.ApiResponse
import com.qleex.masters.dto.AddMasterCredentialDto
import com.qleex.masters.dto.MasterCredentialDto
import com.qleex.masters.dto.ReorderCredentialsDto
import com.qleex.masters.dto.UpdateMasterCredentialDto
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

/**
 * Master trust documents ("Документы"): diplomas, certificates, licenses shown on
 * the public profile. Kept in a DEDICATED controller (not embedded in the master
 * profile DTO) — owner CRUD under /api/v1/app/masters/me/credentials, public read
 * under /api/v1/public/masters/{masterId}/credentials. Mirrors the portfolio
 * endpoints in MasterController.
 */
@RestController
class MasterCredentialController(
    private val masterCredentialService: MasterCredentialService,
) {

    @GetMapping("/api/v1/app/masters/me/credentials")
    @PreAuthorize("hasRole('MASTER')")
    fun listMyCredentials(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<List<MasterCredentialDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterCredentialService.listForOwner(user)))

    @PostMapping("/api/v1/app/masters/me/credentials")
    @PreAuthorize("hasRole('MASTER')")
    fun addCredential(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: AddMasterCredentialDto,
    ): ResponseEntity<ApiResponse<MasterCredentialDto>> =
        ResponseEntity.status(HttpStatus.CREATED)
            .body(ApiResponse.success(masterCredentialService.addCredential(user, dto)))

    @PutMapping("/api/v1/app/masters/me/credentials/reorder")
    @PreAuthorize("hasRole('MASTER')")
    fun reorderCredentials(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: ReorderCredentialsDto,
    ): ResponseEntity<ApiResponse<List<MasterCredentialDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterCredentialService.reorderCredentials(user, dto)))

    @PutMapping("/api/v1/app/masters/me/credentials/{credentialId}")
    @PreAuthorize("hasRole('MASTER')")
    fun updateCredential(
        @AuthenticationPrincipal user: User,
        @PathVariable credentialId: UUID,
        @Valid @RequestBody dto: UpdateMasterCredentialDto,
    ): ResponseEntity<ApiResponse<MasterCredentialDto>> =
        ResponseEntity.ok(ApiResponse.success(masterCredentialService.updateCredential(user, credentialId, dto)))

    @DeleteMapping("/api/v1/app/masters/me/credentials/{credentialId}")
    @PreAuthorize("hasRole('MASTER')")
    fun deleteCredential(
        @AuthenticationPrincipal user: User,
        @PathVariable credentialId: UUID,
    ): ResponseEntity<ApiResponse<Unit>> {
        masterCredentialService.deleteCredential(user, credentialId)
        return ResponseEntity.ok(ApiResponse.success(Unit))
    }

    @GetMapping("/api/v1/public/masters/{masterId}/credentials")
    fun getCredentials(
        @PathVariable masterId: UUID,
    ): ResponseEntity<ApiResponse<List<MasterCredentialDto>>> =
        ResponseEntity.ok(ApiResponse.success(masterCredentialService.listForMaster(masterId)))
}
