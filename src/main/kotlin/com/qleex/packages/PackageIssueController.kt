package com.qleex.packages

import com.qleex.common.response.ApiResponse
import com.qleex.packages.dto.ClientPackageDto
import com.qleex.users.entity.User
import jakarta.validation.Valid
import jakarta.validation.constraints.NotNull
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

data class IssuePackageDto(
    @field:NotNull val clientId: UUID,
)

/**
 * Tier 2 #8 «Абонементы» — manual issue (cash / off-platform abonement). Separate controller so the
 * existing PackageController stays untouched. The endpoint 404s while `app.packages.manual-issue.enabled`
 * is off (enforced in [PackageIssueService]). MASTER-only.
 */
@RestController
@RequestMapping("/api/v1/app/masters/me/packages")
@PreAuthorize("hasRole('MASTER')")
class PackageIssueController(
    private val packageIssueService: PackageIssueService,
) {
    @PostMapping("/{packageId}/issue")
    fun issue(
        @AuthenticationPrincipal user: User,
        @PathVariable packageId: UUID,
        @Valid @RequestBody dto: IssuePackageDto,
    ): ResponseEntity<ApiResponse<ClientPackageDto>> =
        ResponseEntity.ok(ApiResponse.success(packageIssueService.issuePackage(user, packageId, dto.clientId)))
}
