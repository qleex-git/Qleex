package com.qleex.users

import com.qleex.analytics.dto.ClientSelfStatsDto
import com.qleex.analytics.query.ClientSelfStatsQueries
import com.qleex.common.response.ApiResponse
import com.qleex.users.dto.UpdateUserDto
import com.qleex.users.dto.UserDto
import com.qleex.users.entity.User
import com.qleex.users.repository.UserAuthIdentityRepository
import com.qleex.users.repository.UserRepository
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/app")
class WhoamiController(
    private val userAuthIdentityRepository: UserAuthIdentityRepository,
    private val userRepository: UserRepository,
    private val accountDeletionService: AccountDeletionService,
    private val clientSelfStatsQueries: ClientSelfStatsQueries,
    private val uiStateService: UiStateService,
) {

    @GetMapping("/me")
    fun me(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<UserDto>> {
        val identities = userAuthIdentityRepository.findAllByUserId(user.id!!)
        return ResponseEntity.ok(ApiResponse.success(UserDto.from(user, identities)))
    }

    @PutMapping("/me")
    fun updateMe(
        @AuthenticationPrincipal user: User,
        @Valid @RequestBody dto: UpdateUserDto,
    ): ResponseEntity<ApiResponse<UserDto>> {
        user.name = dto.name
        user.avatarUrl = dto.avatarUrl
        // Demographics (V39): gender + birthDate. Both optional; null leaves existing value
        // alone. birthDate must imply ≥18 years — the same floor used at registration in
        // LegalGateService — because the user is bound by an immutable AGE_DECLARATION
        // (users.ageDeclaredAt). Allowing a post-registration birth date that contradicts
        // that signed declaration would create a forged-minor evidence trail (152-ФЗ ст.9
        // burden-of-proof violation).
        dto.gender?.let { user.gender = it }
        dto.birthDate?.let { newBirthDate ->
            val today = java.time.LocalDate.now()
            if (newBirthDate.isAfter(today)) {
                throw com.qleex.common.exception.BusinessRuleException("Дата рождения не может быть в будущем")
            }
            val years = java.time.Period.between(newBirthDate, today).years
            if (years < MIN_REGISTRATION_AGE_YEARS) {
                throw com.qleex.common.exception.BusinessRuleException(
                    "Сервис доступен с $MIN_REGISTRATION_AGE_YEARS лет",
                )
            }
            user.birthDate = newBirthDate
        }
        val saved = userRepository.save(user)
        val identities = userAuthIdentityRepository.findAllByUserId(saved.id!!)
        return ResponseEntity.ok(ApiResponse.success(UserDto.from(saved, identities)))
    }

    @DeleteMapping("/me")
    fun deleteMe(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<UserDto>> {
        accountDeletionService.requestDeletion(user)
        val identities = userAuthIdentityRepository.findAllByUserId(user.id!!)
        return ResponseEntity.ok(ApiResponse.success(UserDto.from(user, identities)))
    }

    @PostMapping("/me/restore")
    fun restoreMe(@AuthenticationPrincipal user: User): ResponseEntity<ApiResponse<UserDto>> {
        accountDeletionService.restoreAccount(user)
        val identities = userAuthIdentityRepository.findAllByUserId(user.id!!)
        return ResponseEntity.ok(ApiResponse.success(UserDto.from(user, identities)))
    }

    @GetMapping("/me/stats")
    fun getMyStats(
        @AuthenticationPrincipal user: User,
    ): ResponseEntity<ApiResponse<ClientSelfStatsDto>> =
        ResponseEntity.ok(ApiResponse.success(clientSelfStatsQueries.getMyStats(user.id!!)))

    /**
     * Shallow-merge a partial UI-state patch into the current user's
     * `users.ui_state` JSONB column. The merge happens atomically at the DB
     * layer (PostgreSQL `jsonb || jsonb`) — two concurrent PATCHes with
     * disjoint keys never lose each other.
     *
     * Body is `Map<String, Any?>`. The [UiStateValidator] rejects any key
     * not in the allowlist enum, any value of the wrong type / oversized,
     * and any patch exceeding the per-request size cap → 400.
     *
     * Returns the freshly-loaded user (after merge) so the FE doesn't need
     * a follow-up whoami refetch.
     */
    @PatchMapping("/me/ui-state")
    fun patchUiState(
        @AuthenticationPrincipal user: User,
        @RequestBody rawPatch: Map<String, Any?>,
    ): ResponseEntity<ApiResponse<UserDto>> {
        val userId = requireNotNull(user.id) { "authenticated user lacks id" }
        uiStateService.merge(userId, rawPatch)
        // Native query bypassed JPA — refetch to read merged jsonb back.
        val saved = userRepository.findById(userId)
            .orElseThrow { IllegalStateException("user $userId vanished post-merge") }
        val identities = userAuthIdentityRepository.findAllByUserId(userId)
        return ResponseEntity.ok(ApiResponse.success(UserDto.from(saved, identities)))
    }

    private companion object {
        // Profile-edit floor — must mirror LegalGateService.MINIMUM_REGISTRATION_AGE.
        // Allowing a sub-18 birth date here would contradict the signed
        // AGE_DECLARATION (users.ageDeclaredAt) and undermine 152-ФЗ ст.9
        // burden-of-proof evidence.
        const val MIN_REGISTRATION_AGE_YEARS = 18
    }
}
